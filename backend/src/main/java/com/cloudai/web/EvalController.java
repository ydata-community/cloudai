package com.cloudai.web;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cloudai.auth.Perm;
import com.cloudai.auth.RequirePerm;
import com.cloudai.auth.UserContext;
import com.cloudai.common.BizException;
import com.cloudai.common.Json;
import com.cloudai.common.PageResult;
import com.cloudai.common.R;
import com.cloudai.entity.Agent;
import com.cloudai.entity.ChatSession;
import com.cloudai.entity.EvalEntities.EvalAnnotation;
import com.cloudai.entity.EvalEntities.EvalCase;
import com.cloudai.entity.EvalEntities.EvalResult;
import com.cloudai.entity.EvalEntities.EvalRun;
import com.cloudai.entity.EvalEntities.EvalTask;
import com.cloudai.entity.RsiEntities.RsiTask;
import com.cloudai.mapper.Mappers.AgentMapper;
import com.cloudai.mapper.Mappers.ChatSessionMapper;
import com.cloudai.mapper.Mappers.EvalAnnotationMapper;
import com.cloudai.mapper.Mappers.EvalCaseMapper;
import com.cloudai.mapper.Mappers.EvalResultMapper;
import com.cloudai.mapper.Mappers.EvalRunMapper;
import com.cloudai.mapper.Mappers.EvalTaskMapper;
import com.cloudai.mapper.Mappers.RsiTaskMapper;
import com.cloudai.service.EvalCaseService;
import com.cloudai.service.EvalService;
import com.cloudai.service.ModelService;
import com.cloudai.service.ScheduleService;
import com.cloudai.service.SpaceService;
import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Agent 评测：评测任务、执行批次、评测结果、候选执行记录 */
@RestController
@RequestMapping("/api/evals")
@RequiredArgsConstructor
public class EvalController {
    private final EvalTaskMapper taskMapper;
    private final EvalRunMapper runMapper;
    private final EvalResultMapper resultMapper;
    private final EvalAnnotationMapper annotationMapper;
    private final EvalCaseMapper caseMapper;
    private final EvalCaseService caseService;
    private final ChatSessionMapper sessionMapper;
    private final AgentMapper agentMapper;
    private final RsiTaskMapper rsiTaskMapper;
    private final EvalService evalService;
    private final ModelService modelService;
    private final SpaceService spaceService;

    // ------------------------------------------------------------------ 任务

    @GetMapping
    @RequirePerm(Perm.EVAL_VIEW)
    public R<List<Map<String, Object>>> list(@RequestParam(required = false) String q) {
        var w = new LambdaQueryWrapper<EvalTask>().eq(EvalTask::getSpaceId, UserContext.spaceId());
        if (q != null && !q.isBlank()) w.and(x -> x.like(EvalTask::getName, q).or().like(EvalTask::getDescription, q));
        w.orderByDesc(EvalTask::getId);
        Map<String, String> agentNames = new HashMap<>();
        List<Map<String, Object>> out = new ArrayList<>();
        for (EvalTask t : taskMapper.selectList(w)) {
            Map<String, Object> m = row(t, agentNames);
            m.putAll(stats(t));
            out.add(m);
        }
        return R.ok(out);
    }

    @GetMapping("/{id}")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<Map<String, Object>> get(@PathVariable Long id) {
        EvalTask t = load(id);
        Map<String, Object> m = row(t, new HashMap<>());
        m.putAll(stats(t));
        m.put("creator", spaceService.userBrief(t.getCreatorId()));
        return R.ok(m);
    }

    private Map<String, Object> row(EvalTask t, Map<String, String> agentNames) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("name", t.getName());
        m.put("description", t.getDescription());
        m.put("agentIds", t.getAgentIds());
        List<Map<String, String>> agents = new ArrayList<>();
        for (String aid : EvalService.texts(t.getAgentIds())) {
            agents.add(Map.of("id", aid, "name", agentNames.computeIfAbsent(aid, k -> {
                Agent a = agentMapper.selectById(k);
                return a == null ? "已删除的 Agent" : a.getName();
            })));
        }
        m.put("agents", agents);
        m.put("sourceType", Objects.requireNonNullElse(t.getSourceType(), EvalService.SOURCE_SESSIONS));
        if (EvalService.isDataset(t)) m.put("caseCount", caseMapper.selectCount(new LambdaQueryWrapper<EvalCase>().eq(EvalCase::getTaskId, t.getId())));
        m.put("judgeModelRef", t.getJudgeModelRef());
        m.put("replayModelRef", t.getReplayModelRef());
        m.put("filters", t.getFilters());
        m.put("criteria", t.getCriteria());
        m.put("passScore", t.getPassScore());
        m.put("skipEvaluated", t.getSkipEvaluated());
        m.put("triggerMode", t.getTriggerMode());
        m.put("cron", t.getCron());
        m.put("timezone", t.getTimezone());
        m.put("nextFireAt", t.getNextFireAt());
        m.put("realtimeSince", t.getRealtimeSince());
        m.put("enabled", t.getEnabled());
        m.put("lastStatus", t.getLastStatus());
        m.put("lastRunAt", t.getLastRunAt());
        m.put("createdAt", t.getCreatedAt());
        m.put("running", evalService.isRunning(t.getId()));
        return m;
    }

    /** 任务维度统计：执行记录按会话、用例评测按「用例 × Agent」取最新一次成功评测（已删除的用例不算） */
    private Map<String, Object> stats(EvalTask t) {
        Long taskId = t.getId();
        boolean dataset = EvalService.isDataset(t);
        List<EvalResult> rs = resultMapper.selectList(new LambdaQueryWrapper<EvalResult>().eq(EvalResult::getTaskId, taskId)
                .eq(EvalResult::getStatus, "success").select(EvalResult::getId, EvalResult::getSessionId, EvalResult::getCaseId,
                        EvalResult::getAgentId, EvalResult::getScore, EvalResult::getPassed)
                .orderByDesc(EvalResult::getId));
        Set<Long> caseIds = new HashSet<>();
        if (dataset) caseMapper.selectList(new LambdaQueryWrapper<EvalCase>().eq(EvalCase::getTaskId, taskId).select(EvalCase::getId))
                .forEach(c -> caseIds.add(c.getId()));
        Map<String, EvalResult> latest = new LinkedHashMap<>();
        for (EvalResult r : rs) {
            if (dataset) {
                if (r.getCaseId() != null && caseIds.contains(r.getCaseId())) latest.putIfAbsent(r.getCaseId() + ":" + r.getAgentId(), r);
            } else latest.putIfAbsent(r.getSessionId(), r);
        }
        BigDecimal sum = BigDecimal.ZERO;
        int pass = 0;
        for (EvalResult r : latest.values()) {
            sum = sum.add(r.getScore() == null ? BigDecimal.ZERO : r.getScore());
            if (Boolean.TRUE.equals(r.getPassed())) pass++;
        }
        int n = latest.size();
        long annotated = n == 0 ? 0 : annotationMapper.selectCount(new LambdaQueryWrapper<EvalAnnotation>()
                .in(EvalAnnotation::getEvalResultId, latest.values().stream().map(EvalResult::getId).toList()));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sessionCount", n);
        m.put("avgScore", n == 0 ? null : sum.divide(BigDecimal.valueOf(n), 1, RoundingMode.HALF_UP));
        m.put("passRate", n == 0 ? null : Math.round(pass * 1000.0 / n) / 10.0);
        m.put("annotatedCount", annotated);
        m.put("runCount", runMapper.selectCount(new LambdaQueryWrapper<EvalRun>().eq(EvalRun::getTaskId, taskId)));
        return m;
    }

    @Data
    public static class CaseReq {
        private Long id;
        private String input;
        private String expected;
        private String criteria;
        private String source;
    }

    @Data
    public static class Req {
        private String name;
        private String description;
        /** sessions（默认）/ dataset */
        private String sourceType;
        /** 用例评测的用例；为 null 时不改动已有用例 */
        private List<CaseReq> cases;
        private List<String> agentIds;
        private String judgeModelRef;
        private String replayModelRef;
        private JsonNode filters;
        private String criteria;
        private Integer passScore;
        private Boolean skipEvaluated;
        private String triggerMode;
        private String cron;
        private String timezone;
        private Boolean enabled;
    }

    @PostMapping
    @RequirePerm(Perm.EVAL_EDIT)
    @Transactional
    public R<Map<String, Object>> create(@RequestBody Req req) {
        EvalTask t = new EvalTask();
        t.setSpaceId(UserContext.spaceId());
        t.setCreatorId(UserContext.userId());
        apply(t, req);
        taskMapper.insert(t);
        if (EvalService.isDataset(t) && req.cases != null) saveCases(t, req.cases);
        return R.ok(row(t, new HashMap<>()));
    }

    @PutMapping("/{id}")
    @RequirePerm(Perm.EVAL_EDIT)
    @Transactional
    public R<Map<String, Object>> update(@PathVariable Long id, @RequestBody Req req) {
        EvalTask t = load(id);
        String before = Objects.requireNonNullElse(t.getSourceType(), EvalService.SOURCE_SESSIONS);
        apply(t, req);
        if (!before.equals(t.getSourceType())) {
            BizException.check(resultMapper.selectCount(new LambdaQueryWrapper<EvalResult>().eq(EvalResult::getTaskId, id)) == 0,
                    "这个任务已经有评测结果，不能切换评测数据来源；请新建一个任务");
        }
        if (EvalService.isDataset(t) && req.cases != null) {
            BizException.check(!evalService.isRunning(id), "任务正在执行中，等执行完再改用例");
            saveCases(t, req.cases);
        }
        taskMapper.updateById(t);
        return R.ok(row(t, new HashMap<>()));
    }

    /** 按 id 增量保存用例：带 id 的更新、不带的新增、没提交的删除（保留 id 才能按用例统计历次得分） */
    private void saveCases(EvalTask t, List<CaseReq> list) {
        BizException.check(list.size() <= EvalService.MAX_SESSIONS_PER_RUN, "评测用例最多 " + EvalService.MAX_SESSIONS_PER_RUN + " 条");
        Map<Long, EvalCase> existing = new HashMap<>();
        caseMapper.selectList(new LambdaQueryWrapper<EvalCase>().eq(EvalCase::getTaskId, t.getId())).forEach(c -> existing.put(c.getId(), c));
        Set<Long> keep = new HashSet<>();
        int seq = 0;
        for (CaseReq c : list) {
            String input = c.input == null ? "" : c.input.strip();
            BizException.check(!input.isEmpty(), "第 " + (seq + 1) + " 条用例的问题是空的");
            BizException.check(input.length() <= 20_000, "第 " + (seq + 1) + " 条用例的问题超过 2 万字");
            String expected = c.expected == null || c.expected.isBlank() ? null : c.expected.strip();
            BizException.check(expected == null || expected.length() <= 50_000, "第 " + (seq + 1) + " 条用例的参考答案超过 5 万字");
            String criteria = c.criteria == null || c.criteria.isBlank() ? null : c.criteria.strip();
            BizException.check(criteria == null || criteria.length() <= 5_000, "第 " + (seq + 1) + " 条用例的评分要点超过 5000 字");
            String source = c.source == null || c.source.isBlank() ? "手工添加" : c.source.strip();
            if (source.length() > 250) source = source.substring(0, 250);
            seq++;
            EvalCase e = c.id == null ? null : existing.get(c.id);
            if (e == null) {
                e = new EvalCase();
                e.setSpaceId(t.getSpaceId());
                e.setTaskId(t.getId());
                e.setSeq(seq);
                e.setInput(input);
                e.setExpected(expected);
                e.setCriteria(criteria);
                e.setSource(source);
                caseMapper.insert(e);
            } else {
                keep.add(e.getId());
                if (e.getSeq() == seq && input.equals(e.getInput()) && Objects.equals(expected, e.getExpected())
                        && Objects.equals(criteria, e.getCriteria()) && source.equals(e.getSource())) continue;
                e.setSeq(seq);
                e.setInput(input);
                e.setExpected(expected);
                e.setCriteria(criteria);
                e.setSource(source);
                caseMapper.updateById(e);
            }
        }
        List<Long> drop = existing.keySet().stream().filter(id -> !keep.contains(id)).toList();
        if (!drop.isEmpty()) caseMapper.deleteBatchIds(drop);
    }

    @GetMapping("/{id}/cases")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<List<Map<String, Object>>> cases(@PathVariable Long id) {
        load(id);
        List<Map<String, Object>> out = new ArrayList<>();
        for (EvalCase c : caseMapper.selectList(new LambdaQueryWrapper<EvalCase>().eq(EvalCase::getTaskId, id)
                .orderByAsc(EvalCase::getSeq).orderByAsc(EvalCase::getId))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.getId());
            m.put("seq", c.getSeq());
            m.put("input", c.getInput());
            m.put("expected", c.getExpected());
            m.put("criteria", c.getCriteria());
            m.put("source", c.getSource());
            m.put("updatedAt", c.getUpdatedAt());
            out.add(m);
        }
        return R.ok(out);
    }

    /** 上传文档解析：表格类返回各工作表的行和猜测的列对应，文本类返回全文和识别出的问答 */
    @PostMapping("/cases/parse")
    @RequirePerm(Perm.EVAL_EDIT)
    public R<JsonNode> parseDoc(@RequestParam("file") MultipartFile file) throws IOException {
        return R.ok(caseService.parse(file));
    }

    @Data
    public static class GenerateReq {
        private String modelRef;
        private String text;
        private Integer count;
        private String hint;
        private String fileName;
    }

    /** 用模型按文档内容生成用例（只返回，不保存；前端确认后随任务保存） */
    @PostMapping("/cases/generate")
    @RequirePerm(Perm.EVAL_EDIT)
    public R<JsonNode> generateCases(@RequestBody GenerateReq req) {
        return R.ok(caseService.generate(UserContext.spaceId(), req.modelRef, req.text, req.count == null ? 10 : req.count, req.hint, req.fileName));
    }

    private void apply(EvalTask t, Req r) {
        String sid = t.getSpaceId();
        BizException.check(r.name != null && !r.name.isBlank(), "请填写任务名称");
        BizException.check(r.agentIds != null && !r.agentIds.isEmpty(), "请至少选择一个 Agent");
        for (String aid : r.agentIds) {
            Agent a = agentMapper.selectById(aid);
            BizException.check(a != null && sid.equals(a.getSpaceId()), "请选择当前空间的 Agent");
        }
        BizException.check(r.judgeModelRef != null && !r.judgeModelRef.isBlank(), "请选择评测模型");
        modelService.resolve(sid, r.judgeModelRef);
        String replay = r.replayModelRef == null || r.replayModelRef.isBlank() ? null : r.replayModelRef;
        if (replay != null) modelService.resolve(sid, replay);
        String mode = r.triggerMode == null ? "manual" : r.triggerMode;
        BizException.check(List.of("manual", "schedule", "realtime").contains(mode), "触发方式无效");
        String source = r.sourceType == null || r.sourceType.isBlank() ? EvalService.SOURCE_SESSIONS : r.sourceType;
        BizException.check(List.of(EvalService.SOURCE_SESSIONS, EvalService.SOURCE_DATASET).contains(source), "评测数据来源无效");
        boolean dataset = EvalService.SOURCE_DATASET.equals(source);
        BizException.check(!dataset || "manual".equals(mode), "用例评测只支持手动执行");

        JsonNode f = r.filters == null || !r.filters.isObject() ? Json.obj() : r.filters;
        String tm = f.path("timeMode").asText("all");
        if ("range".equals(tm)) {
            LocalDateTime from = EvalService.time(f.path("from").asText(null)), to = EvalService.time(f.path("to").asText(null));
            BizException.check(from == null || to == null || !from.isAfter(to), "开始时间不能晚于结束时间");
        }

        t.setName(r.name.trim());
        t.setDescription(r.description);
        t.setSourceType(source);
        var ids = Json.arr();
        r.agentIds.forEach(ids::add);
        t.setAgentIds(ids);
        t.setJudgeModelRef(r.judgeModelRef);
        t.setReplayModelRef(replay);
        t.setFilters(f);
        t.setCriteria(r.criteria);
        t.setPassScore(r.passScore == null ? 60 : Math.max(0, Math.min(100, r.passScore)));
        t.setSkipEvaluated(!dataset && (r.skipEvaluated == null || r.skipEvaluated));
        t.setTimezone(r.timezone == null || r.timezone.isBlank() ? "Asia/Shanghai" : r.timezone);
        boolean wasRealtime = "realtime".equals(t.getTriggerMode()) && Boolean.TRUE.equals(t.getEnabled());
        t.setTriggerMode(mode);
        t.setEnabled(r.enabled == null || r.enabled);
        if ("schedule".equals(mode)) {
            BizException.check(r.cron != null && !r.cron.isBlank(), "请填写执行周期");
            t.setCron(r.cron.trim().replaceAll("\\s+", " "));
            ScheduleService.parse(t.getCron());
            t.setNextFireAt(evalService.nextFire(t, LocalDateTime.now()));
        } else {
            t.setCron(r.cron == null || r.cron.isBlank() ? null : r.cron.trim());
            t.setNextFireAt(null);
        }
        // 实时模式从开启时刻起评测新会话
        if ("realtime".equals(mode) && t.getEnabled() && (!wasRealtime || t.getRealtimeSince() == null)) t.setRealtimeSince(LocalDateTime.now());
        if (!"realtime".equals(mode)) t.setRealtimeSince(null);
    }

    @PutMapping("/{id}/enabled")
    @RequirePerm(Perm.EVAL_EDIT)
    public R<Void> enable(@PathVariable Long id, @RequestBody Map<String, Boolean> body) {
        EvalTask t = load(id);
        boolean en = Boolean.TRUE.equals(body.get("enabled"));
        t.setEnabled(en);
        if ("schedule".equals(t.getTriggerMode())) t.setNextFireAt(en ? evalService.nextFire(t, LocalDateTime.now()) : null);
        if ("realtime".equals(t.getTriggerMode())) t.setRealtimeSince(en ? LocalDateTime.now() : null);
        taskMapper.updateById(t);
        return R.ok();
    }

    @DeleteMapping("/{id}")
    @RequirePerm(Perm.EVAL_EDIT)
    @Transactional
    public R<Void> delete(@PathVariable Long id) {
        EvalTask t = load(id);
        BizException.check(!evalService.isRunning(id), "任务正在执行中，请先停止");
        // RSI 自迭代依赖评测任务提供评分与修改意见：还有自迭代任务在用时不允许删除
        List<RsiTask> deps = rsiTaskMapper.selectList(new LambdaQueryWrapper<RsiTask>().eq(RsiTask::getEvalTaskId, id).last("limit 3"));
        BizException.check(deps.isEmpty(), "RSI 自迭代任务「" + String.join("」「", deps.stream().map(RsiTask::getName).toList())
                + "」依赖该评测任务，请先删除或更换它们的评测任务");
        taskMapper.deleteById(t.getId());
        runMapper.delete(new LambdaQueryWrapper<EvalRun>().eq(EvalRun::getTaskId, id));
        resultMapper.delete(new LambdaQueryWrapper<EvalResult>().eq(EvalResult::getTaskId, id));
        caseMapper.delete(new LambdaQueryWrapper<EvalCase>().eq(EvalCase::getTaskId, id));
        return R.ok();
    }

    @PostMapping("/{id}/run")
    @RequirePerm(Perm.EVAL_EDIT)
    public R<EvalRun> run(@PathVariable Long id) {
        return R.ok(evalService.start(load(id), "manual", UserContext.userId(), null));
    }

    @GetMapping("/{id}/runs")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<PageResult<EvalRun>> runs(@PathVariable Long id, @RequestParam(defaultValue = "1") long page,
                                       @RequestParam(defaultValue = "20") long size) {
        load(id);
        return R.ok(PageResult.of(runMapper.selectPage(new Page<>(page, Math.min(size, 100)),
                new LambdaQueryWrapper<EvalRun>().eq(EvalRun::getTaskId, id).orderByDesc(EvalRun::getId))));
    }

    @PostMapping("/runs/{runId}/stop")
    @RequirePerm(Perm.EVAL_EDIT)
    public R<Void> stop(@PathVariable Long runId) {
        EvalRun run = runMapper.selectById(runId);
        if (run == null || !UserContext.spaceId().equals(run.getSpaceId())) throw BizException.notFound("评测批次");
        evalService.stop(run);
        return R.ok();
    }

    // ------------------------------------------------------------------ 结果

    @GetMapping("/results")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<PageResult<Map<String, Object>>> results(@RequestParam(required = false) Long taskId,
                                                      @RequestParam(required = false) Long runId,
                                                      @RequestParam(required = false) String agentId,
                                                      @RequestParam(required = false) String status,
                                                      @RequestParam(required = false) Boolean passed,
                                                      @RequestParam(required = false) BigDecimal minScore,
                                                      @RequestParam(required = false) BigDecimal maxScore,
                                                      @RequestParam(required = false) String annotated,
                                                      @RequestParam(required = false) String q,
                                                      @RequestParam(defaultValue = "1") long page,
                                                      @RequestParam(defaultValue = "20") long size) {
        var w = new LambdaQueryWrapper<EvalResult>().eq(EvalResult::getSpaceId, UserContext.spaceId());
        if (taskId != null) w.eq(EvalResult::getTaskId, taskId);
        if (runId != null) w.eq(EvalResult::getRunId, runId);
        if (agentId != null && !agentId.isBlank()) w.eq(EvalResult::getAgentId, agentId);
        if (status != null && !status.isBlank()) w.eq(EvalResult::getStatus, status);
        if (passed != null) w.eq(EvalResult::getPassed, passed);
        if (minScore != null) w.ge(EvalResult::getScore, minScore);
        if (maxScore != null) w.le(EvalResult::getScore, maxScore);
        if ("yes".equals(annotated)) w.apply("EXISTS (SELECT 1 FROM eval_annotation a WHERE a.eval_result_id = eval_result.id)");
        if ("no".equals(annotated)) w.apply("NOT EXISTS (SELECT 1 FROM eval_annotation a WHERE a.eval_result_id = eval_result.id)");
        if (q != null && !q.isBlank()) w.and(x -> x.likeRight(EvalResult::getSessionId, q.trim()).or().like(EvalResult::getSessionTitle, q.trim()));
        w.orderByDesc(EvalResult::getId);
        Page<EvalResult> p = resultMapper.selectPage(new Page<>(page, Math.min(size, 100)), w);
        Map<String, String> agentNames = new HashMap<>();
        Map<Long, String> taskNames = new HashMap<>();
        return R.ok(PageResult.of(p, r -> resultRow(r, agentNames, taskNames, false)));
    }

    @GetMapping("/results/{id}")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<Map<String, Object>> result(@PathVariable Long id) {
        return R.ok(resultRow(loadResult(id), new HashMap<>(), new HashMap<>(), true));
    }

    @PostMapping("/results/{id}/rerun")
    @RequirePerm(Perm.EVAL_EDIT)
    public R<Void> rerun(@PathVariable Long id) {
        evalService.rerun(loadResult(id));
        return R.ok();
    }

    public Map<String, Object> resultRow(EvalResult r, Map<String, String> agentNames, Map<Long, String> taskNames, boolean full) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("taskId", r.getTaskId());
        m.put("taskName", taskNames.computeIfAbsent(r.getTaskId(), k -> {
            EvalTask t = taskMapper.selectById(k);
            return t == null ? "已删除的任务" : t.getName();
        }));
        m.put("runId", r.getRunId());
        m.put("sessionId", r.getSessionId() == null || r.getSessionId().isEmpty() ? null : r.getSessionId());
        m.put("replaySessionId", r.getReplaySessionId());
        m.put("caseId", r.getCaseId());
        m.put("agentId", r.getAgentId());
        m.put("agentName", agentNames.computeIfAbsent(r.getAgentId(), k -> {
            Agent a = agentMapper.selectById(k);
            return a == null ? "已删除的 Agent" : a.getName();
        }));
        m.put("agentVersion", r.getAgentVersion());
        m.put("sessionTitle", r.getSessionTitle());
        m.put("sessionModelRef", r.getSessionModelRef());
        m.put("judgeModelRef", r.getJudgeModelRef());
        m.put("status", r.getStatus());
        m.put("score", r.getScore());
        m.put("passed", r.getPassed());
        m.put("dimensions", r.getDimensions());
        m.put("summary", r.getSummary());
        m.put("issueCount", r.getIssues() == null ? 0 : r.getIssues().size());
        m.put("error", r.getError());
        m.put("durationMs", r.getDurationMs());
        m.put("createdAt", r.getCreatedAt());
        m.put("finishedAt", r.getFinishedAt());
        List<EvalAnnotation> anns = annotationMapper.selectList(new LambdaQueryWrapper<EvalAnnotation>()
                .eq(EvalAnnotation::getEvalResultId, r.getId()).orderByDesc(EvalAnnotation::getUpdatedAt));
        m.put("annotationCount", anns.size());
        m.put("humanScore", anns.isEmpty() ? null : anns.get(0).getScore());
        m.put("humanLabel", anns.isEmpty() ? null : anns.get(0).getLabel());
        if (full) {
            m.put("caseData", r.getCaseData());
            m.put("issues", r.getIssues());
            m.put("suggestions", r.getSuggestions());
            m.put("improvedReply", r.getImprovedReply());
            m.put("judgeInputTokens", r.getJudgeInputTokens());
            m.put("judgeOutputTokens", r.getJudgeOutputTokens());
            m.put("sessionLastEventAt", r.getSessionLastEventAt());
        }
        return m;
    }

    // ------------------------------------------------------------------ 候选执行记录

    @Data
    public static class CandidateReq {
        private List<String> agentIds;
        private JsonNode filters;
        private Long taskId;
        private long page = 1;
        private long size = 10;
    }

    /** 预览任务会选中的执行记录（按时间、会话 id、会话内容模糊匹配） */
    @PostMapping("/candidates")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<PageResult<Map<String, Object>>> candidates(@RequestBody CandidateReq req) {
        var ids = Json.arr();
        if (req.agentIds != null) req.agentIds.forEach(ids::add);
        var w = evalService.candidateQuery(UserContext.spaceId(), ids, req.filters);
        w.orderByDesc(ChatSession::getLastEventAt);
        Page<ChatSession> p = sessionMapper.selectPage(new Page<>(Math.max(1, req.page), Math.min(Math.max(1, req.size), 50)), w);
        Map<String, String> agentNames = new HashMap<>();
        return R.ok(PageResult.of(p, s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.getId());
            m.put("title", s.getTitle());
            m.put("agentId", s.getAgentId());
            m.put("agentName", agentNames.computeIfAbsent(s.getAgentId(), k -> {
                Agent a = agentMapper.selectById(k);
                return a == null ? "已删除的 Agent" : a.getName();
            }));
            m.put("agentVersion", s.getAgentVersion());
            m.put("source", s.getSource());
            m.put("status", s.getStatus());
            m.put("modelRef", s.getModelRef());
            m.put("lastEventAt", s.getLastEventAt());
            m.put("createdAt", s.getCreatedAt());
            m.putAll(evalService.preview(s.getId()));
            if (req.taskId != null) {
                EvalResult last = resultMapper.selectOne(new LambdaQueryWrapper<EvalResult>().eq(EvalResult::getTaskId, req.taskId)
                        .eq(EvalResult::getSessionId, s.getId()).eq(EvalResult::getStatus, "success").orderByDesc(EvalResult::getId).last("limit 1"));
                m.put("lastScore", last == null ? null : last.getScore());
            }
            return m;
        }));
    }

    // ------------------------------------------------------------------ 辅助

    private EvalTask load(Long id) {
        EvalTask t = taskMapper.selectById(id);
        if (t == null || !UserContext.spaceId().equals(t.getSpaceId())) throw BizException.notFound("评测任务");
        return t;
    }

    private EvalResult loadResult(Long id) {
        EvalResult r = resultMapper.selectById(id);
        if (r == null || !UserContext.spaceId().equals(r.getSpaceId())) throw BizException.notFound("评测结果");
        return r;
    }
}
