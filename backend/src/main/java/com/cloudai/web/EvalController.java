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
import com.cloudai.common.SheetExport;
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
import org.springframework.http.ResponseEntity;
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
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
        var w = resultQuery(taskId, runId, agentId, status, passed, minScore, maxScore, annotated, q);
        Page<EvalResult> p = resultMapper.selectPage(new Page<>(page, Math.min(size, 100)), w);
        Map<String, String> agentNames = new HashMap<>();
        Map<Long, String> taskNames = new HashMap<>();
        return R.ok(PageResult.of(p, r -> resultRow(r, agentNames, taskNames, false)));
    }

    private LambdaQueryWrapper<EvalResult> resultQuery(Long taskId, Long runId, String agentId, String status, Boolean passed,
                                                       BigDecimal minScore, BigDecimal maxScore, String annotated, String q) {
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
        return w.orderByDesc(EvalResult::getId);
    }

    // ------------------------------------------------------------------ 导出

    private static final int EXPORT_LIMIT = 10_000;
    private static final Map<String, String> RESULT_STATUS = Map.of("pending", "排队中", "running", "评测中", "success", "已评测", "failed", "失败");
    private static final Map<String, String> SEVERITY = Map.of("high", "严重", "medium", "一般", "low", "轻微");

    /**
     * 导出评测结果（Excel / CSV），筛选条件和结果列表一致。
     * 每条结果一行：问题、参考答案、Agent 回复、得分和各维度分、评测意见、人工标注；Excel 另带一张「任务概况」。
     */
    @GetMapping("/results/export")
    @RequirePerm(Perm.EVAL_VIEW)
    public ResponseEntity<byte[]> exportResults(@RequestParam(required = false) Long taskId,
                                                @RequestParam(required = false) Long runId,
                                                @RequestParam(required = false) String agentId,
                                                @RequestParam(required = false) String status,
                                                @RequestParam(required = false) Boolean passed,
                                                @RequestParam(required = false) BigDecimal minScore,
                                                @RequestParam(required = false) BigDecimal maxScore,
                                                @RequestParam(required = false) String annotated,
                                                @RequestParam(required = false) String q,
                                                @RequestParam(defaultValue = "xlsx") String format) {
        EvalTask task = taskId == null ? null : load(taskId);
        List<EvalResult> list = resultMapper.selectList(resultQuery(taskId, runId, agentId, status, passed, minScore, maxScore, annotated, q)
                .last("limit " + (EXPORT_LIMIT + 1)));
        boolean truncated = list.size() > EXPORT_LIMIT;
        if (truncated) list = new ArrayList<>(list.subList(0, EXPORT_LIMIT));
        boolean anyCase = list.stream().anyMatch(r -> caseOf(r) != null);
        boolean anySession = list.stream().anyMatch(r -> caseOf(r) == null);
        if (list.isEmpty()) {
            anyCase = task != null && EvalService.isDataset(task);
            anySession = !anyCase;
        }
        // 用例评测按批次（新的在前）、用例顺序排；会话评测保持最新在前
        if (anyCase && !anySession) {
            list = new ArrayList<>(list);
            list.sort(Comparator.comparing((EvalResult r) -> r.getRunId() == null ? 0L : r.getRunId()).reversed()
                    .thenComparingInt(r -> caseOf(r).path("seq").asInt())
                    .thenComparing(r -> Objects.requireNonNullElse(r.getAgentId(), "")));
        }
        boolean anyReplay = list.stream().anyMatch(r -> r.getReplaySessionId() != null && !r.getReplaySessionId().isBlank());

        // 人工标注：每条结果取最新一条，另给标注人数
        Map<Long, List<EvalAnnotation>> anns = new HashMap<>();
        List<Long> ids = list.stream().map(EvalResult::getId).toList();
        for (int i = 0; i < ids.size(); i += 1000) {
            for (EvalAnnotation a : annotationMapper.selectList(new LambdaQueryWrapper<EvalAnnotation>()
                    .in(EvalAnnotation::getEvalResultId, ids.subList(i, Math.min(ids.size(), i + 1000))).orderByDesc(EvalAnnotation::getUpdatedAt))) {
                anns.computeIfAbsent(a.getEvalResultId(), k -> new ArrayList<>()).add(a);
            }
        }
        // 维度：按首次出现的顺序
        LinkedHashSet<String> dimNames = new LinkedHashSet<>();
        for (EvalResult r : list) if (r.getDimensions() != null) for (JsonNode d : r.getDimensions()) dimNames.add(dimName(d));
        dimNames.remove("");

        List<String> h = new ArrayList<>();
        if (anyCase) h.add("用例序号");
        if (anySession) h.add("会话标题");
        h.add(anySession ? "问题 / 用户输入" : "问题");
        if (anyCase) h.addAll(List.of("参考答案", "评分要点"));
        h.addAll(List.of("Agent", "Agent 版本", "执行模型", "Agent 回复", "状态", "得分", "是否及格"));
        for (String d : dimNames) h.add("维度：" + d);
        h.addAll(List.of("维度点评", "评测结论", "发现的问题", "修改意见", "建议的改写回复",
                "人工评分", "人工结论", "人工意见", "问题标签", "标注人", "标注人数"));
        if (task == null) h.add("评测任务");
        h.add("会话 ID");
        if (anyReplay) h.add("重放会话 ID");
        h.addAll(List.of("评测模型", "执行批次", "评测时间", "耗时（秒）", "评测 tokens", "错误信息", "结果 ID"));
        SheetExport.Sheet sheet = new SheetExport.Sheet("评测结果", h);

        Map<String, String> agentNames = new HashMap<>();
        Map<Long, String> taskNames = new HashMap<>();
        Map<Long, String> users = new HashMap<>();
        Map<String, List<BigDecimal>> dimScores = new LinkedHashMap<>();
        int humanScored = 0, annotatedN = 0;
        BigDecimal humanSum = BigDecimal.ZERO;
        for (EvalResult r : list) {
            JsonNode c = caseOf(r);
            String judged = r.getReplaySessionId() != null && !r.getReplaySessionId().isBlank() ? r.getReplaySessionId() : r.getSessionId();
            Map<String, String> io = evalService.io(judged, 30_000);
            List<EvalAnnotation> as = anns.getOrDefault(r.getId(), List.of());
            EvalAnnotation latest = as.isEmpty() ? null : as.get(0);
            if (!as.isEmpty()) annotatedN++;
            if (latest != null && latest.getScore() != null) {
                humanScored++;
                humanSum = humanSum.add(BigDecimal.valueOf(latest.getScore()));
            }
            Map<String, JsonNode> dims = new HashMap<>();
            List<String> dimComments = new ArrayList<>();
            if (r.getDimensions() != null) {
                for (JsonNode d : r.getDimensions()) {
                    dims.put(dimName(d), d);
                    if (!d.path("comment").asText("").isBlank()) dimComments.add(dimName(d) + "：" + d.path("comment").asText());
                }
            }
            List<Object> row = new ArrayList<>();
            if (anyCase) row.add(c == null ? null : c.path("seq").isNumber() ? c.path("seq").asInt() : null);
            if (anySession) row.add(c == null ? r.getSessionTitle() : null);
            row.add(c != null ? c.path("input").asText("") : io.get("input"));
            if (anyCase) {
                row.add(c == null ? null : c.path("expected").asText(null));
                row.add(c == null ? null : c.path("criteria").asText(null));
            }
            row.add(agentNames.computeIfAbsent(r.getAgentId(), k -> {
                Agent a = agentMapper.selectById(k);
                return a == null ? "已删除的 Agent" : a.getName();
            }));
            row.add(r.getAgentVersion() == null ? null : "v" + r.getAgentVersion());
            row.add(r.getSessionModelRef());
            row.add(io.get("reply"));
            row.add(RESULT_STATUS.getOrDefault(r.getStatus(), r.getStatus()));
            row.add(r.getScore());
            row.add(r.getPassed() == null || !"success".equals(r.getStatus()) ? null : r.getPassed() ? "及格" : "不及格");
            for (String d : dimNames) {
                JsonNode dn = dims.get(d);
                BigDecimal s = dn == null || !dn.path("score").isNumber() ? null : dn.path("score").decimalValue();
                row.add(s);
                if (s != null && "success".equals(r.getStatus())) dimScores.computeIfAbsent(d, k -> new ArrayList<>()).add(s);
            }
            row.add(String.join("\n", dimComments));
            row.add(r.getSummary());
            row.add(issuesText(r.getIssues()));
            row.add(numbered(r.getSuggestions()));
            row.add(r.getImprovedReply());
            row.add(latest == null ? null : latest.getScore());
            row.add(latest == null || latest.getLabel() == null ? null : AnnotationController.LABELS.get(latest.getLabel()));
            row.add(latest == null ? null : latest.getComment());
            row.add(latest == null ? null : tagsText(latest.getTags()));
            row.add(latest == null ? null : userName(users, latest.getAnnotatorId()));
            row.add(as.isEmpty() ? null : as.size());
            if (task == null) row.add(taskNames.computeIfAbsent(r.getTaskId(), k -> {
                EvalTask t = taskMapper.selectById(k);
                return t == null ? "已删除的任务" : t.getName();
            }));
            row.add(r.getSessionId() == null || r.getSessionId().isBlank() ? null : r.getSessionId());
            if (anyReplay) row.add(r.getReplaySessionId());
            row.add(r.getJudgeModelRef());
            row.add(r.getRunId() == null ? null : "#" + r.getRunId());
            row.add(r.getFinishedAt() != null ? r.getFinishedAt() : r.getCreatedAt());
            row.add(r.getDurationMs() == null ? null : BigDecimal.valueOf(r.getDurationMs()).divide(BigDecimal.valueOf(1000), 1, RoundingMode.HALF_UP));
            row.add(r.getJudgeInputTokens() == null && r.getJudgeOutputTokens() == null ? null
                    : Objects.requireNonNullElse(r.getJudgeInputTokens(), 0) + Objects.requireNonNullElse(r.getJudgeOutputTokens(), 0));
            row.add(r.getError());
            row.add(r.getId());
            sheet.add(row);
        }

        List<SheetExport.Sheet> sheets = new ArrayList<>(List.of(sheet));
        if (task != null) {
            SheetExport.Sheet info = new SheetExport.Sheet("任务概况", List.of("项目", "内容")).plain().widths(20, 90);
            boolean ds = EvalService.isDataset(task);
            info.add(SheetExport.row("评测任务", task.getName()));
            if (task.getDescription() != null && !task.getDescription().isBlank()) info.add(SheetExport.row("任务说明", task.getDescription()));
            info.add(SheetExport.row("评测数据", ds ? "评测用例（上传文档），共 "
                    + caseMapper.selectCount(new LambdaQueryWrapper<EvalCase>().eq(EvalCase::getTaskId, task.getId())) + " 条" : "Agent 执行记录"));
            List<String> an = new ArrayList<>();
            if (task.getAgentIds() != null) for (JsonNode a : task.getAgentIds()) an.add(agentNames.computeIfAbsent(a.asText(), k -> {
                Agent ag = agentMapper.selectById(k);
                return ag == null ? "已删除的 Agent" : ag.getName();
            }));
            info.add(SheetExport.row("Agent", String.join("、", an)));
            info.add(SheetExport.row("评测模型", task.getJudgeModelRef()));
            if (ds) info.add(SheetExport.row("执行模型", task.getReplayModelRef() == null ? "Agent 自己配置的模型" : task.getReplayModelRef()));
            else info.add(SheetExport.row("评测方式", task.getReplayModelRef() == null ? "直接评测原会话日志" : "用 " + task.getReplayModelRef() + " 重放后评测"));
            info.add(SheetExport.row("及格线", task.getPassScore() + " 分"));
            if (task.getCriteria() != null && !task.getCriteria().isBlank()) info.add(SheetExport.row("评测标准", task.getCriteria()));
            info.add(SheetExport.row("导出范围", scopeText(runId, agentId, agentNames, status, passed, minScore, maxScore, annotated, q)));
            info.add(SheetExport.row("导出结果", list.size() + " 条" + (truncated ? "（超过 " + EXPORT_LIMIT + " 条，只导出了最新的 " + EXPORT_LIMIT + " 条）" : "")));
            List<EvalResult> ok = list.stream().filter(r -> "success".equals(r.getStatus()) && r.getScore() != null).toList();
            long failed = list.stream().filter(r -> "failed".equals(r.getStatus())).count();
            long unfinished = list.stream().filter(r -> "pending".equals(r.getStatus()) || "running".equals(r.getStatus())).count();
            info.add(SheetExport.row("已评测", ok.size() + " 条" + (failed > 0 ? "，失败 " + failed + " 条" : "") + (unfinished > 0 ? "，未完成 " + unfinished + " 条" : "")));
            info.add(SheetExport.row("平均分", ok.isEmpty() ? "—" : avg(ok.stream().map(EvalResult::getScore).toList())));
            long pass = ok.stream().filter(r -> Boolean.TRUE.equals(r.getPassed())).count();
            info.add(SheetExport.row("及格率", ok.isEmpty() ? "—" : (Math.round(pass * 1000.0 / ok.size()) / 10.0) + "%（" + pass + " / " + ok.size() + "）"));
            dimScores.forEach((d, s) -> info.add(SheetExport.row("维度平均分：" + d, avg(s))));
            info.add(SheetExport.row("已人工标注", annotatedN + " 条"));
            if (humanScored > 0) info.add(SheetExport.row("人工平均分", humanSum.divide(BigDecimal.valueOf(humanScored), 1, RoundingMode.HALF_UP)));
            info.add(SheetExport.row("导出时间", LocalDateTime.now()));
            info.add(SheetExport.row("导出人", userName(users, UserContext.userId())));
            sheets.add(info);
        }
        String name = "评测结果" + (task == null ? "" : "-" + task.getName()) + "-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
        return SheetExport.download(name, format, sheets);
    }

    private static JsonNode caseOf(EvalResult r) {
        return r.getCaseData() != null && r.getCaseData().isObject() ? r.getCaseData() : null;
    }

    private static String dimName(JsonNode d) {
        String n = d.path("name").asText("");
        return n.isBlank() ? d.path("key").asText("") : n;
    }

    private static BigDecimal avg(List<BigDecimal> xs) {
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal x : xs) sum = sum.add(x);
        return xs.isEmpty() ? null : sum.divide(BigDecimal.valueOf(xs.size()), 1, RoundingMode.HALF_UP);
    }

    private static String issuesText(JsonNode issues) {
        if (issues == null || !issues.isArray() || issues.isEmpty()) return null;
        List<String> out = new ArrayList<>();
        int i = 0;
        for (JsonNode x : issues) {
            String step = x.path("step").asText("");
            out.add((++i) + ". [" + SEVERITY.getOrDefault(x.path("severity").asText(""), x.path("severity").asText("问题")) + "] "
                    + (step.isBlank() ? "" : step + "：") + x.path("description").asText(""));
        }
        return String.join("\n", out);
    }

    private static String numbered(JsonNode arr) {
        if (arr == null || !arr.isArray() || arr.isEmpty()) return null;
        List<String> out = new ArrayList<>();
        int i = 0;
        for (JsonNode x : arr) out.add((++i) + ". " + (x.isTextual() ? x.asText() : x.toString()));
        return String.join("\n", out);
    }

    static String tagsText(JsonNode tags) {
        if (tags == null || !tags.isArray() || tags.isEmpty()) return null;
        List<String> out = new ArrayList<>();
        tags.forEach(x -> out.add(x.asText()));
        return String.join("、", out);
    }

    private String userName(Map<Long, String> cache, Long id) {
        if (id == null) return null;
        return cache.computeIfAbsent(id, k -> {
            try {
                Map<String, Object> u = spaceService.userBrief(k);
                Object dn = u == null ? null : u.get("displayName");
                return dn != null && !String.valueOf(dn).isBlank() ? String.valueOf(dn) : u == null ? "用户 #" + k : String.valueOf(u.get("username"));
            } catch (RuntimeException e) {
                return "用户 #" + k;
            }
        });
    }

    private String scopeText(Long runId, String agentId, Map<String, String> agentNames, String status, Boolean passed,
                             BigDecimal minScore, BigDecimal maxScore, String annotated, String q) {
        List<String> sc = new ArrayList<>();
        if (runId != null) sc.add("批次 #" + runId);
        if (agentId != null && !agentId.isBlank()) sc.add("Agent：" + agentNames.computeIfAbsent(agentId, k -> {
            Agent a = agentMapper.selectById(k);
            return a == null ? k : a.getName();
        }));
        if (status != null && !status.isBlank()) sc.add("状态：" + RESULT_STATUS.getOrDefault(status, status));
        if (passed != null) sc.add(passed ? "及格" : "不及格");
        if (minScore != null) sc.add(minScore.stripTrailingZeros().toPlainString() + " 分以上");
        if (maxScore != null) sc.add(maxScore.stripTrailingZeros().scale() > 0
                ? "低于 " + maxScore.setScale(0, RoundingMode.CEILING).toPlainString() + " 分" : "不高于 " + maxScore.toPlainString() + " 分");
        if ("yes".equals(annotated)) sc.add("已人工标注");
        if ("no".equals(annotated)) sc.add("未人工标注");
        if (q != null && !q.isBlank()) sc.add("关键字「" + q.trim() + "」");
        return sc.isEmpty() ? "全部结果" : String.join("，", sc);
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
