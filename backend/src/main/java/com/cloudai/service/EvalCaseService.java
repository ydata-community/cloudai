package com.cloudai.service;

import com.cloudai.common.BizException;
import com.cloudai.common.Json;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/**
 * 评测用例的文档解析：
 * <ul>
 *   <li>表格类（Excel / CSV / JSON）：执行器读出各工作表的行，并猜出「问题 / 参考答案 / 评分要点」列，前端可改列对应关系；</li>
 *   <li>文本类（PDF / Word / TXT / Markdown）：执行器抽出全文，识别「问：/答：」「Q:/A:」这类问答格式；Word 里的表格也按表格返回；</li>
 *   <li>文档里没有现成问答时，可以用模型按文档内容生成用例。</li>
 * </ul>
 * 上传的文件只在解析期间落到 data/tmp 下，解析完立即删除；用例由前端确认后随评测任务保存。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvalCaseService {
    public static final Set<String> DOC_EXTS = Set.of("xlsx", "xlsm", "xls", "csv", "tsv", "json", "jsonl", "pdf", "docx", "txt", "md", "markdown");
    private static final long MAX_DOC_BYTES = 50L * 1024 * 1024;
    private static final int GEN_INPUT_LIMIT = 30_000;
    public static final int MAX_GENERATE = 50;

    private final ExecutorClient executor;
    private final ModelService modelService;
    private final Storage storage;

    public JsonNode parse(MultipartFile file) throws IOException {
        String name = file.getOriginalFilename() == null || file.getOriginalFilename().isBlank()
                ? "document" : Path.of(file.getOriginalFilename().replace('\\', '/')).getFileName().toString();
        String ext = ext(name);
        if ("doc".equals(ext)) throw new BizException("暂不支持旧版 Word（.doc），请在 Word 里另存为 .docx 后上传");
        BizException.check(DOC_EXTS.contains(ext), "不支持 ." + ext + " 文件；支持 Excel（.xlsx / .xls）、CSV、PDF、Word（.docx）、TXT、Markdown、JSON");
        BizException.check(!file.isEmpty(), "文件是空的");
        BizException.check(file.getSize() <= MAX_DOC_BYTES, "文件不能超过 50MB");
        Path dir = storage.root().resolve("tmp").resolve("eval-docs").resolve(Json.uuid());
        try {
            Files.createDirectories(dir);
            Path f = dir.resolve("upload." + ext); // 统一文件名，避免特殊字符
            file.transferTo(f);
            JsonNode r;
            try {
                r = executor.call("POST", "/docs/extract", Json.obj().put("file_path", f.toString()).put("file_name", name), 180);
            } catch (BizException e) {
                throw new BizException(e.getMessage().replaceFirst("^执行器错误: ", ""));
            }
            BizException.check(r instanceof ObjectNode, "解析失败：执行器没有返回结果");
            ObjectNode out = (ObjectNode) r;
            out.put("fileName", name);
            return out;
        } finally {
            Storage.deleteRecursively(dir);
        }
    }

    /** 用模型按文档内容生成用例：返回 {cases:[{input,expected,criteria}], usage, truncated} */
    public JsonNode generate(String spaceId, String modelRef, String text, int count, String hint, String fileName) {
        BizException.check(modelRef != null && !modelRef.isBlank(), "请选择生成用例的模型");
        BizException.check(text != null && !text.isBlank(), "文档里没有可用的文字");
        int n = Math.max(1, Math.min(count, MAX_GENERATE));
        ModelService.Resolved m = modelService.resolve(spaceId, modelRef);
        String doc = text.length() > GEN_INPUT_LIMIT ? text.substring(0, GEN_INPUT_LIMIT) : text;
        String sys = """
                你是 AI Agent 评测集设计专家。根据用户给的文档内容，设计用来评测 AI Agent 的测试用例。
                要求：
                - 每条用例包含 input（用户会向 Agent 提出的问题或指令，独立完整；Agent 看不到这份文档，不要出现「根据文档」「上文」这类说法）、\
                expected（依据文档写出的参考答案，关键要点写全）、criteria（这条用例的评分要点，1-3 条，用分号隔开，可以为空字符串）。
                - 覆盖文档里的不同主题，难度由易到难，不要重复。
                - 只输出一个 JSON 数组，不要输出任何其它内容，不要使用 Markdown 代码块。格式：[{"input":"…","expected":"…","criteria":"…"}]
                """;
        StringBuilder user = new StringBuilder("请设计 ").append(n).append(" 条用例。");
        if (hint != null && !hint.isBlank()) user.append("\n补充要求：").append(hint.trim());
        user.append("\n\n# 文档").append(fileName == null || fileName.isBlank() ? "" : "（" + fileName + "）").append("\n").append(doc);

        int maxTokens = 8192;
        if (m.model().getMaxTokens() != null && m.model().getMaxTokens() > 0) maxTokens = Math.min(m.model().getMaxTokens(), 16384);
        ObjectNode call = Json.obj();
        call.set("model", modelService.toExecutorSpec(m));
        call.put("system", sys);
        call.put("max_tokens", maxTokens);
        call.put("timeout", 300);
        ArrayNode msgs = Json.arr().add(Json.obj().put("role", "user").put("content", user.toString()));
        call.set("messages", msgs);

        int in = 0, out = 0;
        for (int attempt = 1; attempt <= 2; attempt++) {
            JsonNode res = executor.call("POST", "/llm/complete", call, 320);
            in += res.path("usage").path("input_tokens").asInt();
            out += res.path("usage").path("output_tokens").asInt();
            String txt = res.path("text").asText("");
            ArrayNode cases = parseCases(txt, n);
            if (cases != null && !cases.isEmpty()) {
                ObjectNode r = Json.obj();
                r.set("cases", cases);
                r.set("usage", Json.obj().put("input_tokens", in).put("output_tokens", out));
                r.put("truncated", text.length() > GEN_INPUT_LIMIT);
                r.put("usedChars", doc.length());
                return r;
            }
            msgs.add(Json.obj().put("role", "assistant").put("content", RunService.truncate(txt, 4000)));
            msgs.add(Json.obj().put("role", "user").put("content", "你的输出不是有效的 JSON 数组。请严格按要求只输出 JSON 数组。"));
        }
        throw new BizException("模型没有返回有效的用例（JSON 数组），可以换个模型或减少条数再试");
    }

    private static ArrayNode parseCases(String text, int limit) {
        if (text == null) return null;
        int s = text.indexOf('['), e = text.lastIndexOf(']');
        if (s < 0 || e <= s) return null;
        JsonNode arr;
        try {
            arr = Json.M.readTree(text.substring(s, e + 1));
        } catch (IOException ex) {
            return null;
        }
        if (!arr.isArray()) return null;
        ArrayNode out = Json.arr();
        for (JsonNode c : arr) {
            String input = c.path("input").asText("").trim();
            if (input.isEmpty() || out.size() >= limit) continue;
            out.add(Json.obj().put("input", input).put("expected", c.path("expected").asText("").trim())
                    .put("criteria", c.path("criteria").isArray() ? String.join("；", EvalService.texts(c.path("criteria"))) : c.path("criteria").asText("").trim()));
        }
        return out;
    }

    private static String ext(String name) {
        int i = name.lastIndexOf('.');
        return i < 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
    }
}
