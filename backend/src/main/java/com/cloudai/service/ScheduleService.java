package com.cloudai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.cloudai.common.BizException;
import com.cloudai.common.Crypto;
import com.cloudai.common.Json;
import com.cloudai.config.AppProperties;
import com.cloudai.entity.Agent;
import com.cloudai.entity.ChatSession;
import com.cloudai.entity.OpsEntities.MessageChannel;
import com.cloudai.entity.OpsEntities.ScheduleRun;
import com.cloudai.entity.OpsEntities.ScheduleTask;
import com.cloudai.mapper.Mappers.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 定时任务调度：每 15 秒扫描到期任务 → 创建新 Session 并发送任务说明 → 失败重试 → 通知消息接收方。
 * 同一任务上一次仍在执行时，本次记为“已跳过”。
 * 配置了上游依赖的任务：到点先记一条 waiting 运行记录，由 depTick 每 30 秒经 MCP 源检查上游，就绪后再执行。
 * waiting 状态落库，不占执行线程，服务重启后继续检查。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScheduleService {
    private final ScheduleTaskMapper taskMapper;
    private final ScheduleRunMapper runMapper;
    private final AgentMapper agentMapper;
    private final ChatSessionMapper sessionMapper;
    private final MessageChannelMapper channelMapper;
    private final RunService runService;
    private final ExecutorClient executor;
    private final DependencyService dependencyService;
    private final Crypto crypto;
    private final AppProperties props;

    private final ExecutorService pool = Executors.newFixedThreadPool(8, r -> {
        Thread t = new Thread(r, "schedule-run");
        t.setDaemon(true);
        return t;
    });
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();

    @PreDestroy
    void shutdown() {
        pool.shutdownNow();
    }

    /** 5 段 cron -> Spring 6 段 */
    public static CronExpression parse(String cron) {
        String c = cron == null ? "" : cron.trim().replaceAll("\\s+", " ");
        String[] parts = c.split(" ");
        BizException.check(parts.length == 5, "Cron 表达式须为 5 段：分 时 日 月 周");
        // 标准 cron 中日、周同时指定时为“或”，Spring 不支持，二者有一个为 * 时替换为 ?
        if (!"*".equals(parts[2]) && !"*".equals(parts[4])) {
            // 保持原样，Spring 按“且”处理
        }
        try {
            return CronExpression.parse("0 " + c);
        } catch (IllegalArgumentException e) {
            throw new BizException("Cron 表达式无效：" + e.getMessage());
        }
    }

    public List<LocalDateTime> preview(String cron, String tz, int n) {
        CronExpression ce = parse(cron);
        ZoneId zone = ZoneId.of(tz == null || tz.isBlank() ? props.getTimezone() : tz);
        List<LocalDateTime> out = new ArrayList<>();
        ZonedDateTime t = ZonedDateTime.now(zone);
        for (int i = 0; i < n; i++) {
            t = ce.next(t);
            if (t == null) break;
            out.add(t.withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime());
        }
        return out;
    }

    public LocalDateTime next(ScheduleTask t, LocalDateTime after) {
        ZoneId zone = ZoneId.of(t.getTimezone() == null ? props.getTimezone() : t.getTimezone());
        ZonedDateTime base = after.atZone(ZoneId.systemDefault()).withZoneSameInstant(zone);
        ZonedDateTime n = parse(t.getCron()).next(base);
        return n == null ? null : n.withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
    }

    @Scheduled(fixedDelay = 15_000, initialDelay = 20_000)
    public void tick() {
        LocalDateTime now = LocalDateTime.now();
        List<ScheduleTask> due = taskMapper.selectList(new LambdaQueryWrapper<ScheduleTask>()
                .eq(ScheduleTask::getEnabled, true).le(ScheduleTask::getNextFireAt, now));
        for (ScheduleTask t : due) {
            LocalDateTime planned = t.getNextFireAt();
            // 推进下一次触发时间（错过的周期只补最近一次）
            try {
                t.setNextFireAt(next(t, now));
            } catch (Exception e) {
                t.setEnabled(false);
                log.warn("schedule {} cron invalid, disabled", t.getId());
            }
            taskMapper.updateById(t);
            fire(t, planned, false);
        }
    }

    /** 触发一次执行（定时或手动） */
    public ScheduleRun fire(ScheduleTask t, LocalDateTime planned, boolean manual) {
        return fire(t, planned, manual, false);
    }

    /** skipDependencies = 手动触发时不等上游，直接执行 */
    public ScheduleRun fire(ScheduleTask t, LocalDateTime planned, boolean manual, boolean skipDependencies) {
        ScheduleRun run = new ScheduleRun();
        run.setTaskId(t.getId());
        run.setPlannedAt(planned == null ? LocalDateTime.now() : planned);
        run.setBizdate(DependencyService.runBizdate(t, run.getPlannedAt()).toString());
        run.setAttempt(1);
        run.setManual(manual);
        if (!skipDependencies && DependencyService.hasItems(t.getDependencies())) {
            // 有上游依赖：同一任务的多个周期可以同时等待（业务日期不同，互不覆盖）
            LocalDateTime now = LocalDateTime.now();
            run.setStatus("waiting");
            run.setNextCheckAt(now);
            run.setDeadlineAt(now.plusMinutes(t.getDependencies().path("timeoutMinutes").asInt(360)));
            runMapper.insert(run);
            markTask(t.getId(), "waiting");
            return run;
        }
        ScheduleRun started = start(t, run, true);
        return started;
    }

    /**
     * 开始执行：isNew = 新建运行记录（同任务正在执行时记为跳过）；
     * 否则是 waiting 记录放行，同任务正在执行时返回 null，由调用方稍后再试。
     */
    private ScheduleRun start(ScheduleTask t, ScheduleRun run, boolean isNew) {
        if (!inFlight.add(t.getId())) {
            if (!isNew) return null;
            run.setStatus("skipped");
            run.setError("previous scheduled run is still running，上一次执行尚未完成，本次跳过");
            run.setFinishedAt(LocalDateTime.now());
            runMapper.insert(run);
            markTask(t.getId(), "skipped");
            return run;
        }
        run.setStatus("running");
        if (isNew) runMapper.insert(run);
        else runMapper.updateById(run);
        markTask(t.getId(), "running");
        pool.submit(() -> {
            try {
                execute(t, run);
            } catch (Exception e) {
                log.error("schedule run {} failed", run.getId(), e);
                run.setStatus("failed");
                run.setError(e.getMessage());
                run.setFinishedAt(LocalDateTime.now());
                runMapper.updateById(run);
            } finally {
                inFlight.remove(t.getId());
            }
        });
        return run;
    }

    private void markTask(Long taskId, String status) {
        taskMapper.update(null, new LambdaUpdateWrapper<ScheduleTask>().eq(ScheduleTask::getId, taskId)
                .set(ScheduleTask::getLastStatus, status).set(ScheduleTask::getLastRunAt, LocalDateTime.now()));
    }

    // ------------------------------------------------------------------ 上游依赖

    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void depTick() {
        LocalDateTime now = LocalDateTime.now();
        List<ScheduleRun> runs = runMapper.selectList(new LambdaQueryWrapper<ScheduleRun>()
                .eq(ScheduleRun::getStatus, "waiting").le(ScheduleRun::getNextCheckAt, now)
                .orderByAsc(ScheduleRun::getNextCheckAt).last("LIMIT 50"));
        for (ScheduleRun run : runs) {
            try {
                checkWaiting(run, now);
            } catch (Exception e) {
                log.warn("dependency check for run {} failed: {}", run.getId(), e.getMessage());
                run.setNextCheckAt(now.plusMinutes(1));
                runMapper.updateById(run);
            }
        }
    }

    private void checkWaiting(ScheduleRun run, LocalDateTime now) {
        ScheduleTask t = taskMapper.selectById(run.getTaskId());
        if (t == null) {
            finish(null, run, "skipped", "任务已删除，取消等待上游");
            return;
        }
        if (!Boolean.TRUE.equals(t.getEnabled()) && !Boolean.TRUE.equals(run.getManual())) {
            finish(t, run, "skipped", "任务已停用，取消等待上游");
            return;
        }
        JsonNode deps = t.getDependencies();
        if (!DependencyService.hasItems(deps)) {
            release(t, run, now);
            return;
        }
        ObjectNode state = Json.obj().put("checkedAt", now.toString());
        DependencyService.Outcome outcome;
        ArrayNode results = null;
        try {
            results = dependencyService.check(t.getSpaceId(), deps, run.getPlannedAt(), DependencyService.tz(t));
            state.set("results", results);
            outcome = DependencyService.evaluate(deps, results);
        } catch (Exception e) {
            // 执行器不可用等：继续等待，记录原因
            state.put("error", e.getMessage());
            outcome = DependencyService.Outcome.WAITING;
        }
        run.setDepState(state);
        String why = results == null ? state.path("error").asText() : DependencyService.summary(results);
        if (outcome == DependencyService.Outcome.READY) {
            release(t, run, now);
            return;
        }
        if (outcome == DependencyService.Outcome.FAILED && "fail".equals(deps.path("onUpstreamFailed").asText("fail"))) {
            finish(t, run, "failed", "上游任务失败：" + why);
            return;
        }
        if (run.getDeadlineAt() != null && now.isAfter(run.getDeadlineAt())) {
            switch (deps.path("onTimeout").asText("fail")) {
                case "run" -> release(t, run, now);
                case "skip" -> finish(t, run, "skipped", "等待上游超时，已跳过：" + why);
                default -> finish(t, run, "failed", "等待上游超时：" + why);
            }
            return;
        }
        run.setNextCheckAt(now.plusSeconds(deps.path("pollSeconds").asInt(120)));
        runMapper.updateById(run);
    }

    /** 上游就绪：转为执行；同任务正在执行时 30 秒后再试 */
    private void release(ScheduleTask t, ScheduleRun run, LocalDateTime now) {
        if (start(t, run, false) == null) {
            run.setNextCheckAt(now.plusSeconds(30));
            runMapper.updateById(run);
        }
    }

    private void finish(ScheduleTask t, ScheduleRun run, String status, String error) {
        run.setStatus(status);
        run.setError(error);
        run.setFinishedAt(LocalDateTime.now());
        runMapper.updateById(run);
        if (t == null) return;
        markTask(t.getId(), status);
        if ("failed".equals(status)) notifyReceivers(t, run, null);
    }

    /** 手动放行一条等待上游的记录（不再检查依赖） */
    public ScheduleRun releaseWaiting(ScheduleTask t, Long runId) {
        ScheduleRun run = waitingRun(t, runId);
        BizException.check(start(t, run, false) != null, "该任务正在执行中，请稍后再放行");
        return run;
    }

    /** 手动取消一条等待上游的记录 */
    public ScheduleRun cancelWaiting(ScheduleTask t, Long runId) {
        ScheduleRun run = waitingRun(t, runId);
        finish(t, run, "skipped", "已手动取消等待上游");
        return run;
    }

    private ScheduleRun waitingRun(ScheduleTask t, Long runId) {
        ScheduleRun run = runMapper.selectById(runId);
        if (run == null || !t.getId().equals(run.getTaskId())) throw BizException.notFound("执行记录");
        BizException.check("waiting".equals(run.getStatus()), "只有等待上游的记录可以操作");
        return run;
    }

    // ------------------------------------------------------------------ 执行

    /** 任务说明中的业务日期占位符：${bizdate} = yyyy-MM-dd，${bizdate_compact} = yyyyMMdd */
    static String renderPrompt(String prompt, ScheduleRun run) {
        if (prompt == null || !prompt.contains("${bizdate") || run.getBizdate() == null) return prompt;
        LocalDate d = LocalDate.parse(run.getBizdate());
        return prompt.replace("${bizdate_compact}", d.format(DateTimeFormatter.BASIC_ISO_DATE))
                .replace("${bizdate}", d.toString());
    }

    private void execute(ScheduleTask t, ScheduleRun run) {
        Agent agent = agentMapper.selectById(t.getAgentId());
        RunService.RunResult res = null;
        int max = Math.max(0, t.getRetryTimes() == null ? 0 : t.getRetryTimes()) + 1;
        String prompt = renderPrompt(t.getPrompt(), run);
        for (int attempt = 1; attempt <= max; attempt++) {
            run.setAttempt(attempt);
            if (agent == null || !"available".equals(agent.getStatus())) {
                res = new RunService.RunResult("failed", null, "Agent 不存在或已归档", null, null);
                break;
            }
            String title = t.getName() + " · " + run.getPlannedAt().format(DateTimeFormatter.ofPattern("MM-dd HH:mm"));
            try {
                // Agent 编排配置「定时任务 → 会话方式」：merge = 该任务的每次执行都续写在同一个对话里；split（默认）= 每次新建对话
                boolean merge = isMergeMode(agent);
                ChatSession s = merge ? mergedSession(t, agent) : null;
                if (s == null) {
                    s = runService.createSession(agent, new RunService.SessionOptions(merge ? t.getName() + " · 定时任务（合并对话）" : title,
                            "schedule", String.valueOf(t.getId()), t.getCreatorId(), null, t.getRuntimeEnv(), t.getAgentVersion()));
                    if (merge) {
                        t.setMergeSessionId(s.getId());
                        taskMapper.update(null, new LambdaUpdateWrapper<ScheduleTask>().eq(ScheduleTask::getId, t.getId())
                                .set(ScheduleTask::getMergeSessionId, s.getId()));
                    }
                }
                run.setSessionId(s.getId());
                runMapper.updateById(run);
                res = runService.sendAndWait(s, prompt, "schedule", t.getCreatorId(), Duration.ofMinutes(40));
            } catch (Exception e) {
                res = new RunService.RunResult("failed", null, e.getMessage(), run.getSessionId(), null);
            }
            if ("success".equals(res.status())) break;
            if (attempt < max) {
                try {
                    Thread.sleep(Math.min(60_000L * attempt, 300_000L));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        boolean ok = res != null && "success".equals(res.status());
        run.setStatus(ok ? "success" : "failed");
        run.setError(ok ? null : res == null ? "未知错误" : res.error());
        run.setFinishedAt(LocalDateTime.now());
        runMapper.updateById(run);
        markTask(t.getId(), run.getStatus());
        notifyReceivers(t, run, res);
    }

    /** 以 Agent 当前配置为准（不跟随任务固定的版本），改完保存后下一次触发即生效 */
    public static boolean isMergeMode(Agent agent) {
        return agent != null && agent.getConfig() != null
                && "merge".equals(agent.getConfig().path("schedule").path("sessionMode").asText("split"));
    }

    /** 取该任务的合并对话；不存在（首次 / 已被删除 / 任务换了 Agent）时返回 null，由调用方新建 */
    private ChatSession mergedSession(ScheduleTask t, Agent agent) {
        if (t.getMergeSessionId() == null) return null;
        ChatSession s = sessionMapper.selectById(t.getMergeSessionId());
        if (s == null || !agent.getId().equals(s.getAgentId()) || !t.getSpaceId().equals(s.getSpaceId())) return null;
        // 合并对话会持续很久：每次执行前把版本对齐到任务指定的版本（未指定则为最新），避免一直停留在创建时的旧版本
        Integer want = t.getAgentVersion() == null ? agent.getVersion() : t.getAgentVersion();
        String env = t.getRuntimeEnv() == null || t.getRuntimeEnv().isBlank() ? s.getRuntimeEnv() : t.getRuntimeEnv();
        // 跟随最新版本的任务同时跟随 Agent 当前的主模型
        String model = t.getAgentVersion() == null ? agent.getConfig().path("model").path("primary").asText(s.getModelRef()) : s.getModelRef();
        if (model == null || model.isBlank()) model = s.getModelRef();
        if (!want.equals(s.getAgentVersion()) || !java.util.Objects.equals(env, s.getRuntimeEnv()) || !java.util.Objects.equals(model, s.getModelRef())) {
            s.setAgentVersion(want);
            s.setRuntimeEnv(env);
            s.setModelRef(model);
            sessionMapper.update(null, new LambdaUpdateWrapper<ChatSession>().eq(ChatSession::getId, s.getId())
                    .set(ChatSession::getAgentVersion, want).set(ChatSession::getRuntimeEnv, env).set(ChatSession::getModelRef, model));
        }
        return s;
    }

    private void notifyReceivers(ScheduleTask t, ScheduleRun run, RunService.RunResult res) {
        if (t.getReceivers() == null || !t.getReceivers().isArray()) return;
        boolean ok = "success".equals(run.getStatus());
        String link = props.getPublicUrl().replaceAll("/+$", "") + "/sessions/" + run.getSessionId();
        for (JsonNode r : t.getReceivers()) {
            boolean send = ok ? r.path("notifyResult").asBoolean(true) : r.path("notifyFailure").asBoolean(false);
            if (!send) continue;
            try {
                MessageChannel ch = channelMapper.selectById(r.path("channelId").asText());
                if (ch == null || !t.getSpaceId().equals(ch.getSpaceId()) || !"feishu".equals(ch.getType()) || r.path("chatId").asText().isBlank()) continue;
                String text;
                String title;
                if (ok) {
                    title = "✅ " + t.getName();
                    String body = res == null || res.finalText() == null ? "（无文本输出）" : res.finalText();
                    text = RunService.truncate(body, 6000) + "\n\n[查看完整会话](" + link + ")";
                } else {
                    title = "❌ 定时任务执行失败：" + t.getName();
                    text = "**计划时间**：" + run.getPlannedAt().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) +
                            (run.getBizdate() == null ? "" : "\n**业务日期**：" + run.getBizdate()) +
                            "\n**错误**：" + RunService.truncate(run.getError(), 1000) + (run.getSessionId() == null ? "" : "\n\n[查看会话](" + link + ")");
                }
                executor.call("POST", "/feishu/send", Json.obj().put("app_id", ch.getAppId())
                        .put("app_secret", crypto.decrypt(ch.getAppSecretEnc())).put("chat_id", r.path("chatId").asText())
                        .put("title", title).put("text", text), 30);
            } catch (Exception e) {
                log.warn("notify receiver failed: {}", e.getMessage());
            }
        }
    }

    public boolean isRunning(Long taskId) {
        return inFlight.contains(taskId);
    }
}
