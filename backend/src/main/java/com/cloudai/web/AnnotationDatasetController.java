package com.cloudai.web;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cloudai.auth.Perm;
import com.cloudai.auth.RequirePerm;
import com.cloudai.auth.UserContext;
import com.cloudai.common.BizException;
import com.cloudai.common.Json;
import com.cloudai.common.R;
import com.cloudai.common.SheetExport;
import com.cloudai.entity.EvalEntities.AnnotationDataset;
import com.cloudai.entity.EvalEntities.AnnotationItem;
import com.cloudai.entity.EvalEntities.EvalAnnotation;
import com.cloudai.mapper.Mappers.AnnotationDatasetMapper;
import com.cloudai.mapper.Mappers.AnnotationItemMapper;
import com.cloudai.mapper.Mappers.EvalAnnotationMapper;
import com.cloudai.service.EvalCaseService;
import com.cloudai.service.SpaceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 人工打标 · 基于上传文档：用户上传 Excel / CSV / PDF / Word 等文档，按列（或识别出的问答）生成打标数据集，
 * 逐条人工打分、下结论、写意见（标注存在 eval_annotation，mode = dataset），最后可导出带标注的表格。
 */
@RestController
@RequestMapping("/api/annotations")
@RequiredArgsConstructor
public class AnnotationDatasetController {
    public static final int MAX_ITEMS = 2000, MAX_EXTRA = 30;
    private static final Set<String> ROLES = Set.of("input", "reply", "expected", "extra");
    private static final Map<String, String> ROLE_NAMES = Map.of("input", "问题", "reply", "回复", "expected", "参考答案");

    private final AnnotationDatasetMapper datasetMapper;
    private final AnnotationItemMapper itemMapper;
    private final EvalAnnotationMapper annotationMapper;
    private final EvalCaseService caseService;
    private final SpaceService spaceService;
    private final JdbcTemplate jdbc;

    // ------------------------------------------------------------------ 数据集

    @GetMapping("/datasets")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<List<Map<String, Object>>> list() {
        String sid = UserContext.spaceId();
        Map<Long, long[]> counts = new HashMap<>();
        jdbc.query("""
                SELECT i.dataset_id, COUNT(DISTINCT a.item_id) AS n, COUNT(DISTINCT CASE WHEN a.annotator_id = ? THEN a.item_id END) AS mine
                FROM eval_annotation a JOIN annotation_item i ON i.id = a.item_id
                WHERE a.space_id = ? AND a.mode = 'dataset' GROUP BY i.dataset_id""",
                rs -> {
                    counts.put(rs.getLong(1), new long[]{rs.getLong(2), rs.getLong(3)});
                }, UserContext.userId(), sid);
        Map<Long, Object> users = new HashMap<>();
        List<Map<String, Object>> out = new ArrayList<>();
        for (AnnotationDataset d : datasetMapper.selectList(new LambdaQueryWrapper<AnnotationDataset>()
                .eq(AnnotationDataset::getSpaceId, sid).orderByDesc(AnnotationDataset::getId))) {
            Map<String, Object> m = brief(d);
            long[] c = counts.getOrDefault(d.getId(), new long[]{0, 0});
            m.put("annotatedCount", c[0]);
            m.put("myCount", c[1]);
            m.put("creator", users.computeIfAbsent(d.getCreatorId(), this::user));
            out.add(m);
        }
        return R.ok(out);
    }

    private Map<String, Object> brief(AnnotationDataset d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("name", d.getName());
        m.put("fileName", d.getFileName());
        m.put("fieldDefs", d.getFieldDefs());
        m.put("itemCount", d.getItemCount());
        m.put("creatorId", d.getCreatorId());
        m.put("createdAt", d.getCreatedAt());
        return m;
    }

    /** 上传文档解析（不保存）：和评测用例共用解析，表格返回各工作表的行，文本返回全文和识别出的问答 */
    @PostMapping("/datasets/parse")
    @RequirePerm(Perm.EVAL_ANNOTATE)
    public R<JsonNode> parse(@RequestParam("file") MultipartFile file) throws IOException {
        return R.ok(caseService.parse(file));
    }

    @Data
    public static class Column {
        private String role;
        private String name;
    }

    @Data
    public static class ItemReq {
        private String input;
        private String reply;
        private String expected;
        private List<String> extra;
        private String source;
    }

    @Data
    public static class CreateReq {
        private String name;
        private String fileName;
        private List<Column> columns;
        private List<ItemReq> items;
    }

    /** 新建数据集：前端按列对应关系整理好每一行，一次提交 */
    @PostMapping("/datasets")
    @RequirePerm(Perm.EVAL_ANNOTATE)
    @Transactional
    public R<Map<String, Object>> create(@RequestBody CreateReq req) {
        String sid = UserContext.spaceId();
        BizException.check(req.name != null && !req.name.isBlank(), "请填写数据集名称");
        BizException.check(req.columns != null && !req.columns.isEmpty(), "缺少列定义");
        BizException.check(req.items != null && !req.items.isEmpty(), "没有可打标的数据");
        BizException.check(req.items.size() <= MAX_ITEMS, "一个数据集最多 " + MAX_ITEMS + " 条，请拆成多个文件上传");

        ArrayNode defs = Json.arr();
        Set<String> seen = new HashSet<>();
        int extras = 0;
        for (Column c : req.columns) {
            BizException.check(c != null && ROLES.contains(c.role), "列定义无效");
            BizException.check("extra".equals(c.role) || seen.add(c.role), "「" + ROLE_NAMES.get(c.role) + "」只能对应一列");
            if ("extra".equals(c.role)) extras++;
            String n = c.name == null || c.name.isBlank() ? ROLE_NAMES.getOrDefault(c.role, "列 " + (defs.size() + 1)) : c.name.trim();
            defs.add(Json.obj().put("role", c.role).put("name", cut(n, 64)));
        }
        BizException.check(seen.contains("input") || seen.contains("reply"), "请至少指定「问题」或「回复」对应的列");
        BizException.check(extras <= MAX_EXTRA, "其他信息最多保留 " + MAX_EXTRA + " 列");

        List<Object[]> rows = new ArrayList<>();
        for (ItemReq it : req.items) {
            if (it == null) continue;
            String input = blankToNull(cut(it.input, 20_000)), reply = blankToNull(cut(it.reply, 100_000)), expected = blankToNull(cut(it.expected, 20_000));
            if (input == null && reply == null) continue;
            ArrayNode extra = Json.arr();
            for (int i = 0; i < extras; i++) {
                String v = it.extra != null && i < it.extra.size() ? it.extra.get(i) : null;
                extra.add(v == null ? "" : cut(v, 5000));
            }
            rows.add(new Object[]{input, reply, expected, extra.toString(), cut(it.source, 250)});
        }
        BizException.check(!rows.isEmpty(), "没有可打标的数据：每条至少要有问题或回复");

        AnnotationDataset d = new AnnotationDataset();
        d.setSpaceId(sid);
        d.setName(cut(req.name.trim(), 128));
        d.setFileName(cut(req.fileName, 250));
        d.setFieldDefs(defs);
        d.setItemCount(rows.size());
        d.setCreatorId(UserContext.userId());
        datasetMapper.insert(d);

        List<Object[]> batch = new ArrayList<>();
        int seq = 0;
        for (Object[] r : rows) {
            batch.add(new Object[]{sid, d.getId(), ++seq, r[0], r[1], r[2], r[3], r[4]});
            if (batch.size() == 500) {
                insertItems(batch);
                batch.clear();
            }
        }
        if (!batch.isEmpty()) insertItems(batch);
        Map<String, Object> m = brief(datasetMapper.selectById(d.getId()));
        m.put("annotatedCount", 0);
        m.put("myCount", 0);
        return R.ok(m);
    }

    private void insertItems(List<Object[]> batch) {
        jdbc.batchUpdate("INSERT INTO annotation_item (space_id, dataset_id, seq, input, reply, expected, extra, source) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", batch);
    }

    @PutMapping("/datasets/{id}")
    @RequirePerm(Perm.EVAL_ANNOTATE)
    public R<Void> rename(@PathVariable Long id, @RequestBody Map<String, String> body) {
        AnnotationDataset d = own(id);
        String name = body.get("name");
        BizException.check(name != null && !name.isBlank(), "请填写数据集名称");
        d.setName(cut(name.trim(), 128));
        datasetMapper.updateById(d);
        return R.ok();
    }

    /** 删除数据集：连同里面的数据和所有人的标注 */
    @DeleteMapping("/datasets/{id}")
    @RequirePerm(Perm.EVAL_ANNOTATE)
    @Transactional
    public R<Map<String, Object>> delete(@PathVariable Long id) {
        AnnotationDataset d = own(id);
        int anns = annotationMapper.delete(new LambdaQueryWrapper<EvalAnnotation>().eq(EvalAnnotation::getMode, "dataset")
                .inSql(EvalAnnotation::getItemId, "SELECT id FROM annotation_item WHERE dataset_id = " + d.getId()));
        int items = itemMapper.delete(new LambdaQueryWrapper<AnnotationItem>().eq(AnnotationItem::getDatasetId, d.getId()));
        datasetMapper.deleteById(d.getId());
        return R.ok(Map.of("items", items, "annotations", anns));
    }

    /** 只有创建人或有「编辑评测」权限的人能改名、删除 */
    private AnnotationDataset own(Long id) {
        AnnotationDataset d = load(id);
        BizException.check(UserContext.userId().equals(d.getCreatorId()) || UserContext.has(Perm.EVAL_EDIT), "只有创建人或评测管理员可以修改、删除这个数据集");
        return d;
    }

    private AnnotationDataset load(Long id) {
        AnnotationDataset d = id == null ? null : datasetMapper.selectById(id);
        if (d == null || !UserContext.spaceId().equals(d.getSpaceId())) throw BizException.notFound("打标数据集");
        return d;
    }

    // ------------------------------------------------------------------ 单条数据

    /** 一条打标数据的完整内容（抽屉左侧显示） */
    @GetMapping("/items/{id}")
    @RequirePerm(Perm.EVAL_VIEW)
    public R<Map<String, Object>> item(@PathVariable Long id) {
        AnnotationItem it = itemMapper.selectById(id);
        if (it == null || !UserContext.spaceId().equals(it.getSpaceId())) throw BizException.notFound("打标数据");
        AnnotationDataset d = datasetMapper.selectById(it.getDatasetId());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", it.getId());
        m.put("datasetId", it.getDatasetId());
        m.put("datasetName", d == null ? "已删除的数据集" : d.getName());
        m.put("seq", it.getSeq());
        m.put("input", it.getInput());
        m.put("reply", it.getReply());
        m.put("expected", it.getExpected());
        m.put("source", it.getSource());
        Map<String, String> names = new LinkedHashMap<>();
        List<Map<String, String>> fields = new ArrayList<>();
        int i = 0;
        if (d != null && d.getFieldDefs() != null) {
            for (JsonNode c : d.getFieldDefs()) {
                String role = c.path("role").asText(), name = c.path("name").asText();
                if ("extra".equals(role)) {
                    String v = it.getExtra() != null && i < it.getExtra().size() ? it.getExtra().get(i).asText("") : "";
                    i++;
                    if (!v.isBlank()) fields.add(Map.of("name", name, "value", v));
                } else {
                    names.put(role, name);
                }
            }
        }
        m.put("names", names);
        m.put("fields", fields);
        return R.ok(m);
    }

    // ------------------------------------------------------------------ 导出

    /** 导出数据集和标注：原来的列在前，后面接人工评分、结论、意见等；一条数据有多人标注时每人一行，没标注的也保留一行 */
    @GetMapping("/datasets/{id}/export")
    @RequirePerm(Perm.EVAL_VIEW)
    public ResponseEntity<byte[]> export(@PathVariable Long id, @RequestParam(defaultValue = "xlsx") String format) {
        AnnotationDataset d = load(id);
        List<Map<String, String>> extraDefs = new ArrayList<>();
        Map<String, String> names = new LinkedHashMap<>();
        if (d.getFieldDefs() != null) {
            for (JsonNode c : d.getFieldDefs()) {
                if ("extra".equals(c.path("role").asText())) extraDefs.add(Map.of("name", c.path("name").asText()));
                else names.put(c.path("role").asText(), c.path("name").asText());
            }
        }
        List<String> original = new ArrayList<>();
        for (String role : List.of("input", "reply", "expected")) if (names.containsKey(role)) original.add(names.get(role));
        extraDefs.forEach(x -> original.add(x.get("name")));
        // 打标数据自己的序号放第一列；原文件里也有「序号」列时换个名字，免得两列同名
        List<String> h = new ArrayList<>(List.of(original.contains("序号") ? "打标序号" : "序号"));
        h.addAll(original);
        h.addAll(List.of("人工评分", "人工结论", "问题标签", "人工意见", "修正后的回复", "标注人", "标注时间", "来源"));
        SheetExport.Sheet sheet = new SheetExport.Sheet(d.getName(), h);

        List<AnnotationItem> items = itemMapper.selectList(new LambdaQueryWrapper<AnnotationItem>().eq(AnnotationItem::getDatasetId, d.getId())
                .orderByAsc(AnnotationItem::getSeq).orderByAsc(AnnotationItem::getId));
        Map<Long, List<EvalAnnotation>> anns = new HashMap<>();
        for (EvalAnnotation a : annotationMapper.selectList(new LambdaQueryWrapper<EvalAnnotation>().eq(EvalAnnotation::getMode, "dataset")
                .inSql(EvalAnnotation::getItemId, "SELECT id FROM annotation_item WHERE dataset_id = " + d.getId())
                .orderByAsc(EvalAnnotation::getUpdatedAt))) {
            anns.computeIfAbsent(a.getItemId(), k -> new ArrayList<>()).add(a);
        }
        Map<Long, Object> users = new HashMap<>();
        Map<String, Integer> labels = new LinkedHashMap<>();
        for (String k : List.of("good", "acceptable", "bad")) labels.put(AnnotationController.LABELS.get(k), 0);
        int annotated = 0, records = 0, scored = 0;
        BigDecimal sum = BigDecimal.ZERO;
        for (AnnotationItem it : items) {
            List<EvalAnnotation> as = anns.getOrDefault(it.getId(), List.of());
            if (!as.isEmpty()) annotated++;
            List<EvalAnnotation> each = new ArrayList<>(as);
            if (each.isEmpty()) each.add(null);
            for (EvalAnnotation a : each) {
                List<Object> row = new ArrayList<>();
                row.add(it.getSeq());
                if (names.containsKey("input")) row.add(it.getInput());
                if (names.containsKey("reply")) row.add(it.getReply());
                if (names.containsKey("expected")) row.add(it.getExpected());
                for (int i = 0; i < extraDefs.size(); i++) row.add(it.getExtra() != null && i < it.getExtra().size() ? it.getExtra().get(i).asText("") : "");
                if (a == null) {
                    for (int i = 0; i < 7; i++) row.add(null);
                } else {
                    records++;
                    String label = a.getLabel() == null ? null : AnnotationController.LABELS.get(a.getLabel());
                    if (label != null) labels.merge(label, 1, Integer::sum);
                    if (a.getScore() != null) {
                        scored++;
                        sum = sum.add(BigDecimal.valueOf(a.getScore()));
                    }
                    row.add(a.getScore());
                    row.add(label);
                    row.add(EvalController.tagsText(a.getTags()));
                    row.add(a.getComment());
                    row.add(a.getCorrectedReply());
                    row.add(name(users.computeIfAbsent(a.getAnnotatorId(), this::user)));
                    row.add(a.getUpdatedAt());
                }
                row.add(it.getSource());
                sheet.add(row);
            }
        }

        SheetExport.Sheet info = new SheetExport.Sheet("统计", List.of("项目", "内容")).plain().widths(16, 70);
        info.add(SheetExport.row("数据集", d.getName()));
        if (d.getFileName() != null) info.add(SheetExport.row("上传文件", d.getFileName()));
        info.add(SheetExport.row("数据条数", items.size()));
        info.add(SheetExport.row("已标注条数", annotated));
        info.add(SheetExport.row("标注记录", records + " 条（一条数据可以有多人标注）"));
        labels.forEach((k, v) -> info.add(SheetExport.row("结论：" + k, v)));
        info.add(SheetExport.row("人工平均分", scored == 0 ? "—" : sum.divide(BigDecimal.valueOf(scored), 1, RoundingMode.HALF_UP)));
        info.add(SheetExport.row("导出时间", LocalDateTime.now()));
        info.add(SheetExport.row("导出人", name(users.computeIfAbsent(UserContext.userId(), this::user))));
        return SheetExport.download("打标结果-" + d.getName() + "-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")),
                format, List.of(sheet, info));
    }

    // ------------------------------------------------------------------ 工具

    private Object user(Long id) {
        try {
            return spaceService.userBrief(id);
        } catch (RuntimeException e) {
            return Map.of("id", id, "displayName", "用户 #" + id, "username", "");
        }
    }

    private static String name(Object u) {
        if (!(u instanceof Map<?, ?> m)) return null;
        Object dn = m.get("displayName");
        return dn != null && !String.valueOf(dn).isBlank() ? String.valueOf(dn) : String.valueOf(m.get("username"));
    }

    private static String cut(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
