package com.cloudai.web;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cloudai.auth.Perm;
import com.cloudai.auth.RequirePerm;
import com.cloudai.auth.UserContext;
import com.cloudai.common.BizException;
import com.cloudai.common.PageResult;
import com.cloudai.common.R;
import com.cloudai.entity.Agent;
import com.cloudai.entity.EvalEntities.EvalResult;
import com.cloudai.entity.EvalEntities.EvalTask;
import com.cloudai.entity.RsiEntities.RsiRun;
import com.cloudai.entity.RsiEntities.RsiTask;
import com.cloudai.mapper.Mappers.AgentMapper;
import com.cloudai.mapper.Mappers.EvalResultMapper;
import com.cloudai.mapper.Mappers.EvalTaskMapper;
import com.cloudai.mapper.Mappers.RsiRunMapper;
import com.cloudai.mapper.Mappers.RsiTaskMapper;
import com.cloudai.service.EvalService;
import com.cloudai.service.RsiService;
import com.cloudai.service.SpaceService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** RSI 自迭代：定时根据评测任务的结果改写 Agent 提示词（任务、执行记录、采纳 / 忽略 / 回滚） */
@RestController
@RequestMapping("/api/rsi")
@RequiredArgsConstructor
public class RsiController {
    private static final Set<String> CRON_MODES = Set.of("hourly", "daily", "workday", "weekly", "monthly", "cron");

    private final RsiTaskMapper taskMapper;
    private final RsiRunMapper runMapper;
    private final EvalTaskMapper evalTaskMapper;
    private final EvalResultMapper resultMapper;
    private final AgentMapper agentMapper;
    private final RsiService rsiService;
    private final SpaceService spaceService;

    // ------------------------------------------------------------------ 选项

    /** 新建任务时的可选项：Agent、评测任务（含各自覆盖的 Agent 与已有评测结果数） */
    @GetMapping("/options")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<Map<String, Object>> options() {
        String sid = UserContext.spaceId();
        List<Map<String, Object>> agents = new ArrayList<>();
        for (Agent a : agentMapper.selectList(new LambdaQueryWrapper<Agent>().eq(Agent::getSpaceId, sid).orderByDesc(Agent::getUpdatedAt))) {
            agents.add(agentBrief(a));
        }
        // 每个评测任务、每个 Agent 已有多少条成功的评测结果
        Map<Long, Map<String, Long>> counts = new HashMap<>();
        for (Map<String, Object> r : resultMapper.selectMaps(new QueryWrapper<EvalResult>()
                .select("task_id AS taskId", "agent_id AS agentId", "COUNT(*) AS cnt")
                .eq("space_id", sid).eq("status", "success").groupBy("task_id", "agent_id"))) {
            if (r.get("taskId") == null || r.get("agentId") == null) continue;
            counts.computeIfAbsent(((Number) r.get("taskId")).longValue(), k -> new HashMap<>())
                    .put(r.get("agentId").toString(), ((Number) r.get("cnt")).longValue());
        }
        List<Map<String, Object>> evals = new ArrayList<>();
        for (EvalTask t : evalTaskMapper.selectList(new LambdaQueryWrapper<EvalTask>().eq(EvalTask::getSpaceId, sid).orderByDesc(EvalTask::getId))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.getId());
            m.put("name", t.getName());
            m.put("agentIds", EvalService.texts(t.getAgentIds()));
            m.put("judgeModelRef", t.getJudgeModelRef());
            m.put("triggerMode", t.getTriggerMode());
            m.put("enabled", t.getEnabled());
            m.put("passScore", t.getPassScore());
            m.put("lastRunAt", t.getLastRunAt());
            m.put("resultCounts", counts.getOrDefault(t.getId(), Map.of()));
            evals.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("agents", agents);
        out.put("evalTasks", evals);
        return R.ok(out);
    }

    // ------------------------------------------------------------------ 任务

    @GetMapping
    @RequirePerm(Perm.EVAL_VIEW)
    public R<List<Map<String, Object>>> list(@RequestParam(required = false) String q) {
        var w = new LambdaQueryWrapper<RsiTask>().eq(RsiTask::getSpaceId, UserContext.spaceId());
        if (q != null && !q.isBlank()) w.like(RsiTask::getName, q);
        w.orderByDesc(RsiTask::getId);
        Map<String, Agent> agents = new HashMap<>();
        Map<Long, EvalTask> evals = new HashMap<>();
        List<Map<String, Object>> out = new ArrayList<>();
        for (RsiTask t : taskMapper.selectList(w)) out.add(row(t, agents, evals));
        return R.ok(out);
    }

    @GetMapping("/{id}")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<Map<String, Object>> get(@PathVariable Long id) {
        return R.ok(row(load(id), new HashMap<>(), new HashMap<>()));
    }

    @Data
    public static class Req {
        private String name;
        private String agentId;
        private Long evalTaskId;
        private String optimizerModelRef;
        private String cronMode;
        private String cron;
        private String timezone;
        private Boolean enabled;
        private Boolean runEvalFirst;
        private Integer minSamples;
        private Integer targetScore;
        private Boolean autoApply;
        private String extraInstruction;
    }

    @PostMapping
    @RequirePerm(Perm.EVAL_EDIT)
    public R<Map<String, Object>> create(@RequestBody Req req) {
        // 自迭代会修改 Agent 的提示词，创建者必须同时具备编辑 Agent 的权限
        UserContext.require(Perm.AGENT_EDIT);
        RsiTask t = new RsiTask();
        t.setSpaceId(UserContext.spaceId());
        t.setCreatorId(UserContext.userId());
        t.setCreatedAt(LocalDateTime.now());
        fill(t, req);
        taskMapper.insert(t);
        return R.ok(row(t, new HashMap<>(), new HashMap<>()));
    }

    @PutMapping("/{id}")
    @RequirePerm(Perm.EVAL_EDIT)
    public R<Map<String, Object>> update(@PathVariable Long id, @RequestBody Req req) {
        UserContext.require(Perm.AGENT_EDIT);
        RsiTask t = load(id);
        BizException.check(!rsiService.isRunning(id), "任务正在执行中，请等待完成后再修改");
        BizException.check(req.agentId == null || req.agentId.equals(t.getAgentId()) || runMapper.selectCount(
                new LambdaQueryWrapper<RsiRun>().eq(RsiRun::getTaskId, id)) == 0, "已有迭代记录的任务不能更换 Agent，请新建任务");
        fill(t, req);
        taskMapper.updateById(t);
        return R.ok(row(t, new HashMap<>(), new HashMap<>()));
    }

    private void fill(RsiTask t, Req req) {
        t.setName(req.name == null ? null : req.name.trim());
        t.setAgentId(req.agentId);
        t.setEvalTaskId(req.evalTaskId);
        t.setOptimizerModelRef(req.optimizerModelRef);
        t.setCronMode(req.cronMode != null && CRON_MODES.contains(req.cronMode) ? req.cronMode : "cron");
        t.setCron(req.cron == null ? "" : req.cron.trim().replaceAll("\\s+", " "));
        t.setTimezone(req.timezone == null || req.timezone.isBlank() ? "Asia/Shanghai" : req.timezone);
        t.setEnabled(req.enabled == null || req.enabled);
        t.setRunEvalFirst(req.runEvalFirst == null || req.runEvalFirst);
        t.setMinSamples(req.minSamples == null ? 3 : req.minSamples);
        t.setTargetScore(req.targetScore == null ? 90 : req.targetScore);
        t.setAutoApply(Boolean.TRUE.equals(req.autoApply));
        t.setExtraInstruction(req.extraInstruction == null ? null : req.extraInstruction.trim());
        rsiService.validate(t);
        t.setNextFireAt(Boolean.TRUE.equals(t.getEnabled()) ? rsiService.nextFire(t, LocalDateTime.now()) : null);
    }

    @PutMapping("/{id}/enabled")
    @RequirePerm(Perm.EVAL_EDIT)
    public R<Void> enable(@PathVariable Long id, @RequestBody Map<String, Boolean> body) {
        UserContext.require(Perm.AGENT_EDIT);
        RsiTask t = load(id);
        boolean en = Boolean.TRUE.equals(body.get("enabled"));
        if (en) rsiService.validate(t); // 依赖的评测任务被删、不再覆盖该 Agent 时不允许启用
        t.setEnabled(en);
        t.setNextFireAt(en ? rsiService.nextFire(t, LocalDateTime.now()) : null);
        taskMapper.updateById(t);
        return R.ok();
    }

    @DeleteMapping("/{id}")
    @RequirePerm(Perm.EVAL_EDIT)
    @Transactional
    public R<Void> delete(@PathVariable Long id) {
        RsiTask t = load(id);
        BizException.check(!rsiService.isRunning(id), "任务正在执行中，请等待完成后再删除");
        taskMapper.deleteById(t.getId());
        runMapper.delete(new LambdaQueryWrapper<RsiRun>().eq(RsiRun::getTaskId, id));
        return R.ok();
    }

    /** 立即迭代一轮 */
    @PostMapping("/{id}/run")
    @RequirePerm(Perm.EVAL_EDIT)
    public R<Map<String, Object>> run(@PathVariable Long id) {
        UserContext.require(Perm.AGENT_EDIT);
        RsiTask t = load(id);
        rsiService.validate(t);
        return R.ok(runRow(rsiService.start(t, "manual", UserContext.userId()), false));
    }

    // ------------------------------------------------------------------ 迭代记录

    @GetMapping("/{id}/runs")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<PageResult<Map<String, Object>>> runs(@PathVariable Long id, @RequestParam(defaultValue = "1") long page,
                                                  @RequestParam(defaultValue = "20") long size) {
        load(id);
        // 列表不取提示词全文
        var w = new LambdaQueryWrapper<RsiRun>().select(RsiRun.class, f -> !"old_prompt".equals(f.getColumn()) && !"new_prompt".equals(f.getColumn()))
                .eq(RsiRun::getTaskId, id).orderByDesc(RsiRun::getId);
        return R.ok(PageResult.of(runMapper.selectPage(new Page<>(page, Math.min(size, 100)), w), r -> runRow(r, false)));
    }

    @GetMapping("/runs/{runId}")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<Map<String, Object>> runDetail(@PathVariable Long runId) {
        RsiRun r = loadRun(runId);
        Map<String, Object> m = runRow(r, true);
        Agent a = agentMapper.selectById(r.getAgentId());
        m.put("agent", a == null ? null : agentBrief(a));
        // 提案生成（或采纳）后 Agent 的提示词又被改过：采纳 / 回滚会覆盖那些修改，前端需要二次确认
        m.put("conflict", switch (r.getStatus()) {
            case "pending" -> rsiService.promptChangedSince(r, false);
            case "applied" -> rsiService.promptChangedSince(r, true);
            default -> false;
        });
        return R.ok(m);
    }

    @Data
    public static class ApplyReq {
        /** 人工编辑后的提示词，为空则使用提案原文 */
        private String prompt;
        /** Agent 提示词在提案之后被改过时，需要显式确认覆盖 */
        private Boolean force;
    }

    @PostMapping("/runs/{runId}/apply")
    @RequirePerm(Perm.AGENT_EDIT)
    public R<Map<String, Object>> apply(@PathVariable Long runId, @RequestBody(required = false) ApplyReq req) {
        RsiRun r = loadRun(runId);
        boolean force = req != null && Boolean.TRUE.equals(req.force);
        BizException.check(force || !"pending".equals(r.getStatus()) || !rsiService.promptChangedSince(r, false),
                "提案生成后 Agent 的提示词被修改过，采纳会覆盖这些修改，请确认后重试");
        return R.ok(runRow(rsiService.apply(r, UserContext.userId(), req == null ? null : req.prompt), true));
    }

    @PostMapping("/runs/{runId}/reject")
    @RequirePerm(Perm.EVAL_EDIT)
    public R<Map<String, Object>> reject(@PathVariable Long runId) {
        return R.ok(runRow(rsiService.reject(loadRun(runId), UserContext.userId()), false));
    }

    @PostMapping("/runs/{runId}/rollback")
    @RequirePerm(Perm.AGENT_EDIT)
    public R<Map<String, Object>> rollback(@PathVariable Long runId, @RequestBody(required = false) ApplyReq req) {
        RsiRun r = loadRun(runId);
        boolean force = req != null && Boolean.TRUE.equals(req.force);
        BizException.check(force || !"applied".equals(r.getStatus()) || !rsiService.promptChangedSince(r, true),
                "采纳之后 Agent 的提示词又被修改过，回滚会覆盖这些修改，请确认后重试");
        return R.ok(runRow(rsiService.rollback(r, UserContext.userId()), true));
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> row(RsiTask t, Map<String, Agent> agents, Map<Long, EvalTask> evals) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("name", t.getName());
        m.put("agentId", t.getAgentId());
        Agent a = agents.computeIfAbsent(t.getAgentId(), agentMapper::selectById);
        m.put("agent", a == null ? null : agentBrief(a));
        m.put("evalTaskId", t.getEvalTaskId());
        EvalTask et = evals.computeIfAbsent(t.getEvalTaskId(), evalTaskMapper::selectById);
        if (et != null) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("id", et.getId());
            e.put("name", et.getName());
            e.put("judgeModelRef", et.getJudgeModelRef());
            e.put("covers", a != null && RsiService.covers(et, a.getId()));
            m.put("evalTask", e);
        } else {
            m.put("evalTask", null);
        }
        m.put("optimizerModelRef", t.getOptimizerModelRef());
        m.put("cronMode", t.getCronMode());
        m.put("cron", t.getCron());
        m.put("timezone", t.getTimezone());
        m.put("enabled", t.getEnabled());
        m.put("runEvalFirst", t.getRunEvalFirst());
        m.put("minSamples", t.getMinSamples());
        m.put("targetScore", t.getTargetScore());
        m.put("autoApply", t.getAutoApply());
        m.put("extraInstruction", t.getExtraInstruction());
        m.put("nextFireAt", t.getNextFireAt());
        m.put("lastStatus", t.getLastStatus());
        m.put("lastRunAt", t.getLastRunAt());
        m.put("createdAt", t.getCreatedAt());
        m.put("creator", spaceService.userBrief(t.getCreatorId()));
        m.put("running", rsiService.isRunning(t.getId()));
        if (t.getId() != null) {
            m.put("pending", rsiService.pendingCount(t.getId()));
            m.put("applied", runMapper.selectCount(new LambdaQueryWrapper<RsiRun>().eq(RsiRun::getTaskId, t.getId()).eq(RsiRun::getStatus, "applied")));
            m.put("runs", runMapper.selectCount(new LambdaQueryWrapper<RsiRun>().eq(RsiRun::getTaskId, t.getId())));
            RsiRun last = runMapper.selectOne(new LambdaQueryWrapper<RsiRun>()
                    .select(RsiRun::getId, RsiRun::getStatus, RsiRun::getStage, RsiRun::getAvgScore, RsiRun::getSampleCount, RsiRun::getMessage,
                            RsiRun::getBaseVersion, RsiRun::getNewVersion, RsiRun::getCreatedAt)
                    .eq(RsiRun::getTaskId, t.getId()).orderByDesc(RsiRun::getId).last("limit 1"));
            m.put("lastRun", last == null ? null : runRow(last, false));
        }
        return m;
    }

    private Map<String, Object> runRow(RsiRun r, boolean full) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("taskId", r.getTaskId());
        m.put("agentId", r.getAgentId());
        m.put("triggerType", r.getTriggerType());
        m.put("status", r.getStatus());
        m.put("stage", r.getStage());
        m.put("baseVersion", r.getBaseVersion());
        m.put("newVersion", r.getNewVersion());
        m.put("evalRunId", r.getEvalRunId());
        m.put("sampleCount", r.getSampleCount());
        m.put("avgScore", r.getAvgScore());
        m.put("message", r.getMessage());
        m.put("changes", r.getChanges());
        m.put("optimizerModelRef", r.getOptimizerModelRef());
        m.put("inputTokens", r.getInputTokens());
        m.put("outputTokens", r.getOutputTokens());
        m.put("appliedAt", r.getAppliedAt());
        m.put("createdAt", r.getCreatedAt());
        m.put("finishedAt", r.getFinishedAt());
        if (full) {
            m.put("analysis", r.getAnalysis());
            m.put("oldPrompt", r.getOldPrompt());
            m.put("newPrompt", r.getNewPrompt());
            m.put("creator", spaceService.userBrief(r.getCreatorId()));
            m.put("appliedBy", spaceService.userBrief(r.getAppliedBy()));
        }
        return m;
    }

    private Map<String, Object> agentBrief(Agent a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("name", a.getName());
        m.put("identifier", a.getIdentifier());
        m.put("avatar", a.getAvatar());
        m.put("version", a.getVersion());
        return m;
    }

    private RsiTask load(Long id) {
        RsiTask t = taskMapper.selectById(id);
        if (t == null || !UserContext.spaceId().equals(t.getSpaceId())) throw BizException.notFound("自迭代任务");
        return t;
    }

    private RsiRun loadRun(Long id) {
        RsiRun r = runMapper.selectById(id);
        if (r == null || !UserContext.spaceId().equals(r.getSpaceId())) throw BizException.notFound("迭代记录");
        return r;
    }
}
