package com.cloudai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cloudai.common.BizException;
import com.cloudai.common.Json;
import com.cloudai.entity.Agent;
import com.cloudai.entity.ChatSession;
import com.cloudai.entity.OpsEntities.FileInfo;
import com.cloudai.entity.SessionEvent;
import com.cloudai.mapper.Mappers.AgentMapper;
import com.cloudai.mapper.Mappers.FileInfoMapper;
import com.cloudai.mapper.Mappers.SessionEventMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 历史对话 → Markdown 总结文档（总结版，不是逐字稿），保存到文件中心「产物文件 · 对话总结」。
 * 有可用模型时由模型撰写；没有模型或模型调用失败时退化为按轮次提取的提纲版，保证功能始终可用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionSummaryService {
    private final SessionEventMapper eventMapper;
    private final FileInfoMapper fileMapper;
    private final AgentMapper agentMapper;
    private final ModelService modelService;
    private final ExecutorClient executor;
    private final Storage storage;

    public static final String SOURCE = "summary";
    static final int TRANSCRIPT_LIMIT = 60_000;
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

    /** mode：llm=模型总结 outline=提纲版；notice：需要告诉用户的说明（如模型不可用的原因） */
    public record Summary(String content, String mode, String model, String notice, FileInfo file, int rounds) {}

    public Summary summarize(ChatSession s, String modelRef, Long userId) {
        List<SessionEvent> events = eventMapper.selectList(new LambdaQueryWrapper<SessionEvent>()
                .eq(SessionEvent::getSessionId, s.getId())
                .in(SessionEvent::getType, "input", "agent", "tool", "error")
                .orderByAsc(SessionEvent::getSeq));
        int rounds = (int) events.stream().filter(e -> "input".equals(e.getType())).count();
        BizException.check(events.stream().anyMatch(e -> "input".equals(e.getType()) || "agent".equals(e.getType())),
                "会话还没有对话内容，无法生成总结");
        Agent agent = agentMapper.selectById(s.getAgentId());

        String ref = pickModel(s, agent, modelRef);
        String body, mode = "llm", notice = null;
        if (ref == null) {
            body = outline(events);
            mode = "outline";
            notice = "空间还没有可用模型，已生成按轮次提取的提纲版；配置模型后可重新生成总结版";
        } else {
            try {
                body = byModel(s, ref, events);
            } catch (Exception e) {
                log.warn("summarize session {} by {} failed: {}", s.getId(), ref, e.getMessage());
                body = outline(events);
                mode = "outline";
                notice = "模型调用失败（" + RunService.truncate(String.valueOf(e.getMessage()), 120) + "），已生成按轮次提取的提纲版";
            }
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime from = events.get(0).getCreatedAt(), to = events.get(events.size() - 1).getCreatedAt();
        StringBuilder md = new StringBuilder();
        md.append("# 对话总结：").append(oneLine(s.getTitle())).append("\n\n");
        md.append("| 项目 | 内容 |\n| --- | --- |\n");
        md.append("| Agent | ").append(agent == null ? "（已删除）" : cell(agent.getName())).append(" · v").append(s.getAgentVersion()).append(" |\n");
        md.append("| 会话 ID | `").append(s.getId()).append("` |\n");
        md.append("| 对话时间 | ").append(from == null ? "—" : from.format(TS)).append(" ~ ").append(to == null ? "—" : to.format(TS)).append(" |\n");
        md.append("| 对话轮次 | ").append(rounds).append(" 轮 |\n");
        md.append("| 生成方式 | ").append("llm".equals(mode) ? "模型总结（" + ref + "）" : "提纲版（未使用模型）").append(" |\n");
        md.append("| 生成时间 | ").append(now.format(TS)).append(" |\n\n");
        md.append(body.strip()).append('\n');

        FileInfo f = save(s, md.toString(), now, userId, mode, ref);
        return new Summary(md.toString(), mode, "llm".equals(mode) ? ref : null, notice, f, rounds);
    }

    /** 依次尝试：指定模型 → 会话模型 → Agent 主模型 → 空间默认模型；都不可用返回 null */
    private String pickModel(ChatSession s, Agent agent, String modelRef) {
        Set<String> cands = new LinkedHashSet<>();
        if (modelRef != null && !modelRef.isBlank()) cands.add(modelRef);
        if (s.getModelRef() != null && !s.getModelRef().isBlank()) cands.add(s.getModelRef());
        if (agent != null && agent.getConfig() != null) {
            String p = agent.getConfig().path("model").path("primary").asText("");
            if (!p.isBlank()) cands.add(p);
        }
        String def = modelService.defaultRef(s.getSpaceId());
        if (def != null) cands.add(def);
        for (String c : cands) {
            try {
                modelService.resolve(s.getSpaceId(), c);
                return c;
            } catch (BizException ignored) {
                // 模型已被删除，试下一个
            }
        }
        return null;
    }

    private String byModel(ChatSession s, String ref, List<SessionEvent> events) {
        ObjectNode call = Json.obj();
        call.set("model", modelService.toExecutorSpec(modelService.resolve(s.getSpaceId(), ref)));
        call.put("system", """
                你是对话复盘助手。请把用户与 Agent 的一段历史对话整理成一份精炼的 Markdown 总结文档（总结版，不是逐字稿）。
                要求：
                - 使用与对话相同的语言；只依据对话内容，不要编造；保留关键数字、命令、文件名和结论。
                - 按下面的结构输出，某一节没有内容时写「无」：
                  ## 概述（2~4 句话说明这次对话在解决什么、结果如何）
                  ## 关键问题与结论（列表，每条一个问题及其结论）
                  ## 过程要点（按时间顺序，说明 Agent 做了什么、用了哪些工具、得到什么结果）
                  ## 产出与数据（生成的文件、关键数据、链接）
                  ## 待办与后续建议
                - 不要输出一级标题，不要用代码块包裹全文，不要输出与总结无关的客套话。""");
        call.set("messages", Json.arr().add(Json.obj().put("role", "user")
                .put("content", "会话标题：" + oneLine(s.getTitle()) + "\n\n以下是对话记录（按时间顺序）：\n\n" + transcript(events))));
        call.put("max_tokens", 3000);
        call.put("temperature", 0.2);
        call.put("timeout", 180);
        JsonNode res = executor.call("POST", "/llm/complete", call, 200);
        String text = res.path("text").asText("").strip();
        // 个别模型会把全文包进 ```markdown 代码块
        if (text.startsWith("```")) {
            int nl = text.indexOf('\n');
            int end = text.lastIndexOf("```");
            if (nl > 0 && end > nl) text = text.substring(nl + 1, end).strip();
        }
        BizException.check(!text.isBlank(), "模型没有返回内容");
        return text;
    }

    /** 给模型看的对话记录：超长时保留开头 1/3 与结尾 2/3 */
    static String transcript(List<SessionEvent> events) {
        List<String> parts = new ArrayList<>();
        for (SessionEvent e : events) {
            String body = switch (e.getType()) {
                case "input" -> "【用户】\n" + RunService.truncate(e.getContent(), 4000);
                case "agent" -> "【Agent】\n" + RunService.truncate(e.getContent(), 6000);
                case "tool" -> "【工具 " + e.getName() + "（" + e.getStatus() + "）】参数：" + RunService.truncate(e.getContent(), 600)
                        + "\n结果：" + RunService.truncate(e.getResult(), 1200);
                case "error" -> "【错误】" + RunService.truncate(e.getContent(), 800);
                default -> null;
            };
            if (body != null) parts.add(body);
        }
        String all = String.join("\n\n", parts);
        if (all.length() <= TRANSCRIPT_LIMIT) return all;
        int head = TRANSCRIPT_LIMIT / 3, tail = TRANSCRIPT_LIMIT - head;
        return all.substring(0, head) + "\n\n……（中间 " + (all.length() - TRANSCRIPT_LIMIT) + " 字已省略）……\n\n" + all.substring(all.length() - tail);
    }

    /** 不依赖模型的提纲版：每轮「用户问题 + 用到的工具 + Agent 最终回复摘要」 */
    static String outline(List<SessionEvent> events) {
        StringBuilder sb = new StringBuilder();
        List<String> questions = new ArrayList<>();
        StringBuilder detail = new StringBuilder();
        int round = 0;
        String question = null, answer = null, error = null;
        Set<String> tools = new LinkedHashSet<>();
        for (int i = 0; i <= events.size(); i++) {
            SessionEvent e = i < events.size() ? events.get(i) : null;
            boolean flush = e == null || "input".equals(e.getType());
            if (flush && (question != null || answer != null)) {
                round++;
                questions.add(oneLine(RunService.truncate(question == null ? "（无用户输入）" : question, 80)));
                detail.append("### 第 ").append(round).append(" 轮\n\n");
                detail.append("- **用户**：").append(oneLine(RunService.truncate(question == null ? "—" : question, 300))).append('\n');
                if (!tools.isEmpty()) detail.append("- **调用工具**：").append(String.join("、", tools)).append('\n');
                if (answer != null) detail.append("- **Agent 回复**：").append(oneLine(RunService.truncate(answer, 600))).append('\n');
                else detail.append("- **Agent 回复**：（本轮没有回复）\n");
                if (error != null) detail.append("- **错误**：").append(oneLine(RunService.truncate(error, 200))).append('\n');
                detail.append('\n');
                question = null;
                answer = null;
                error = null;
                tools.clear();
            }
            if (e == null) break;
            switch (e.getType()) {
                case "input" -> question = e.getContent();
                case "agent" -> answer = e.getContent();
                case "tool" -> {
                    if (e.getName() != null) tools.add(e.getName());
                }
                case "error" -> error = e.getContent();
                default -> {
                }
            }
        }
        sb.append("## 概述\n\n本次对话共 ").append(round).append(" 轮。以下为按轮次提取的提纲，未经过模型归纳。\n\n");
        sb.append("## 用户提出的问题\n\n");
        for (int i = 0; i < questions.size(); i++) sb.append(i + 1).append(". ").append(questions.get(i)).append('\n');
        sb.append("\n## 过程要点\n\n").append(detail);
        return sb.toString();
    }

    private FileInfo save(ChatSession s, String content, LocalDateTime now, Long userId, String mode, String ref) {
        try {
            String title = Storage.safe(RunService.truncate(oneLine(s.getTitle()), 40).replace("…", ""));
            String fileName = "对话总结-" + (title.isBlank() ? s.getId().substring(0, 8) : title) + "-" + now.format(STAMP) + ".md";
            long prev = fileMapper.selectCount(new LambdaQueryWrapper<FileInfo>()
                    .eq(FileInfo::getSessionId, s.getId()).eq(FileInfo::getSource, SOURCE));
            Path dir = storage.filesDir(s.getSpaceId(), "artifact").resolve(s.getId());
            Files.createDirectories(dir);
            String id = Json.uuid();
            Path dst = dir.resolve("summary_" + id.substring(0, 8) + ".md");
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            Files.write(dst, bytes);
            FileInfo f = new FileInfo();
            f.setId(id);
            f.setSpaceId(s.getSpaceId());
            f.setName("对话总结 · " + oneLine(RunService.truncate(s.getTitle(), 80)));
            f.setFileName(fileName);
            f.setCategory("artifact");
            f.setSource(SOURCE);
            f.setSize((long) bytes.length);
            f.setMimeType("text/markdown");
            f.setDirPath(storage.rel(dir));
            f.setStoragePath(storage.rel(dst));
            f.setSessionId(s.getId());
            f.setAgentId(s.getAgentId());
            f.setVersion((int) prev + 1);
            f.setMetadata(Json.obj().put("kind", "session-summary").put("mode", mode).put("model", ref));
            f.setUploaderId(userId);
            fileMapper.insert(f);
            return f;
        } catch (Exception e) {
            throw new BizException("保存总结文档失败: " + e.getMessage());
        }
    }

    private static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").strip();
    }

    private static String cell(String s) {
        return oneLine(s).replace("|", "\\|");
    }
}
