package com.cloudai.service;

import com.cloudai.common.BizException;
import com.cloudai.common.Json;
import com.cloudai.entity.OpsEntities.ScheduleTask;
import com.cloudai.entity.PluginEntities.ToolPlugin;
import com.cloudai.mapper.Mappers.ToolPluginMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * 定时任务上游依赖：配置校验、按业务日期通过空间内的 MCP 源检查外部平台（Heart / DataWorks）实例状态。
 * 平台差异由 executor 的适配器（app/dependency.py）抹平，这里只认统一状态 ready / waiting / failed / error。
 *
 * dependencies JSON：
 * {mode: all|any, bizdateOffset: -1, pollSeconds, timeoutMinutes, onTimeout: fail|skip|run, onUpstreamFailed: fail|wait,
 *  items: [{platform: heart|dataworks, pluginId, taskKey, projectId?, bizdateOffset: -1, cycleNo?, acceptRerun?}]}
 */
@Service
@RequiredArgsConstructor
public class DependencyService {
    public static final Set<String> PLATFORMS = Set.of("heart", "dataworks");

    public enum Outcome { READY, WAITING, FAILED }

    private final ToolPluginMapper pluginMapper;
    private final ExecutorClient executor;

    public static boolean hasItems(JsonNode deps) {
        return deps != null && deps.path("items").isArray() && !deps.path("items").isEmpty();
    }

    /** 校验并规范化依赖配置；没有依赖项时返回 null（任务按原逻辑直接执行） */
    public JsonNode normalize(String spaceId, JsonNode deps) {
        if (!hasItems(deps)) return null;
        JsonNode items = deps.get("items");
        BizException.check(items.size() <= 20, "上游依赖最多 20 个");
        ObjectNode out = Json.obj();
        String mode = deps.path("mode").asText("all");
        BizException.check(Set.of("all", "any").contains(mode), "依赖模式只能是全部满足或任一满足");
        String onTimeout = deps.path("onTimeout").asText("fail");
        BizException.check(Set.of("fail", "skip", "run").contains(onTimeout), "超时策略只能是失败 / 跳过 / 照常执行");
        String onFailed = deps.path("onUpstreamFailed").asText("fail");
        BizException.check(Set.of("fail", "wait").contains(onFailed), "上游失败策略只能是失败或继续等待");
        out.put("mode", mode)
                .put("bizdateOffset", offset(deps.path("bizdateOffset").asInt(-1)))
                .put("pollSeconds", clamp(deps.path("pollSeconds").asInt(120), 30, 3600))
                .put("timeoutMinutes", clamp(deps.path("timeoutMinutes").asInt(360), 5, 2880))
                .put("onTimeout", onTimeout)
                .put("onUpstreamFailed", onFailed);
        ArrayNode arr = out.putArray("items");
        for (JsonNode it : items) {
            BizException.check(it.isObject(), "依赖项格式错误");
            String platform = it.path("platform").asText("").toLowerCase();
            BizException.check(PLATFORMS.contains(platform), "不支持的依赖平台：" + platform);
            String key = it.path("taskKey").asText("").trim();
            BizException.check(!key.isBlank(), "heart".equals(platform) ? "请填写 Heart 任务编码" : "请填写 DataWorks 节点 ID");
            if ("dataworks".equals(platform)) BizException.check(!it.path("projectId").asText("").isBlank(), "请填写 DataWorks 项目 ID");
            if (it.hasNonNull("extraArgs")) BizException.check(it.get("extraArgs").isObject(), "额外参数须为 JSON 对象");
            if (it.hasNonNull("bizdateFormat")) BizException.check(Set.of("ms", "yyyy-MM-dd", "yyyyMMdd").contains(it.get("bizdateFormat").asText()), "业务日期格式只能是 ms / yyyy-MM-dd / yyyyMMdd");
            ToolPlugin p = loadPlugin(spaceId, it.path("pluginId").asLong(0));
            ObjectNode n = ((ObjectNode) it).deepCopy();
            n.put("platform", platform).put("taskKey", key).put("pluginId", p.getId())
                    .put("bizdateOffset", offset(it.path("bizdateOffset").asInt(-1)));
            arr.add(n);
        }
        return out;
    }

    /** 本次执行的业务日期：计划时间（任务时区下）+ 任务级偏移，默认 T-1；用于 prompt 中的 ${bizdate} */
    public static LocalDate runBizdate(ScheduleTask t, LocalDateTime planned) {
        int off = hasItems(t.getDependencies()) ? t.getDependencies().path("bizdateOffset").asInt(-1) : -1;
        return bizdate(planned, tz(t), off);
    }

    public static LocalDate bizdate(LocalDateTime planned, String tz, int offset) {
        return planned.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneId.of(tz)).toLocalDate().plusDays(offset);
    }

    public static String tz(ScheduleTask t) {
        return t.getTimezone() == null || t.getTimezone().isBlank() ? "Asia/Shanghai" : t.getTimezone();
    }

    /** 检查全部依赖项，返回 [{key, platform, taskKey, bizdate, state, detail, instanceId, rawStatus}] */
    public ArrayNode check(String spaceId, JsonNode deps, LocalDateTime planned, String tz) {
        ArrayNode out = Json.arr();
        ArrayNode checks = Json.arr();
        Map<Long, ObjectNode> specs = new HashMap<>();
        int i = 0;
        for (JsonNode it : deps.path("items")) {
            String key = String.valueOf(i++);
            String bizdate = bizdate(planned, tz, it.path("bizdateOffset").asInt(-1)).toString();
            ObjectNode r = Json.obj().put("key", key).put("platform", it.path("platform").asText())
                    .put("taskKey", it.path("taskKey").asText()).put("bizdate", bizdate);
            out.add(r);
            ObjectNode spec;
            try {
                spec = specs.computeIfAbsent(it.path("pluginId").asLong(), id -> pluginSpec(spaceId, id));
            } catch (BizException e) {
                r.put("state", "error").put("detail", e.getMessage());
                continue;
            }
            ObjectNode item = ((ObjectNode) it).deepCopy().put("timezone", tz);
            ObjectNode c = Json.obj().put("key", key).put("bizdate", bizdate);
            c.set("plugin", spec);
            c.set("item", item);
            checks.add(c);
        }
        if (!checks.isEmpty()) {
            ObjectNode body = Json.obj();
            body.set("checks", checks);
            JsonNode res = executor.call("POST", "/dependency/check", body, 120);
            Map<String, JsonNode> byKey = new HashMap<>();
            for (JsonNode x : res.path("results")) byKey.put(x.path("key").asText(), x);
            for (JsonNode n : out) {
                ObjectNode r = (ObjectNode) n;
                if (r.has("state")) continue;
                JsonNode x = byKey.get(r.path("key").asText());
                if (x == null) {
                    r.put("state", "error").put("detail", "执行器未返回该依赖的检查结果");
                    continue;
                }
                r.put("state", x.path("state").asText("error")).put("detail", x.path("detail").asText(""));
                r.set("instanceId", x.get("instanceId"));
                r.set("rawStatus", x.get("rawStatus"));
            }
        }
        return out;
    }

    /** all：全部 ready 放行、任一 failed 即失败；any：任一 ready 放行、全部 failed 才失败。error 一律视为继续等待 */
    public static Outcome evaluate(JsonNode deps, JsonNode results) {
        int ready = 0, failed = 0, n = results.size();
        for (JsonNode r : results) {
            String s = r.path("state").asText();
            if ("ready".equals(s)) ready++;
            else if ("failed".equals(s)) failed++;
        }
        if ("any".equals(deps.path("mode").asText("all"))) {
            if (ready > 0) return Outcome.READY;
            return failed == n ? Outcome.FAILED : Outcome.WAITING;
        }
        if (ready == n) return Outcome.READY;
        return failed > 0 ? Outcome.FAILED : Outcome.WAITING;
    }

    /** 未就绪依赖的说明，用于运行记录与飞书通知 */
    public static String summary(JsonNode results) {
        StringJoiner j = new StringJoiner("；");
        for (JsonNode r : results) {
            if ("ready".equals(r.path("state").asText())) continue;
            String detail = r.path("detail").asText("");
            j.add(r.path("platform").asText() + ":" + r.path("taskKey").asText() + "@" + r.path("bizdate").asText()
                    + " " + r.path("state").asText() + (detail.isBlank() ? "" : "（" + detail + "）"));
        }
        String s = j.toString();
        return s.length() > 900 ? s.substring(0, 900) + "…" : s;
    }

    private ObjectNode pluginSpec(String spaceId, Long id) {
        ToolPlugin p = loadPlugin(spaceId, id);
        BizException.check(!Boolean.FALSE.equals(p.getEnabled()), "MCP 源「" + p.getName() + "」已停用");
        ObjectNode spec = Json.obj().put("endpoint", p.getEndpoint())
                .put("transport", Objects.toString(p.getTransport(), "streamable-http"));
        JsonNode conf = p.getConfig();
        ObjectNode h = Json.obj();
        if (p.getHeaders() != null) for (JsonNode x : p.getHeaders())
            if (!x.path("name").asText().isBlank()) h.put(x.path("name").asText(), x.path("value").asText());
        String bearer = conf == null ? null : conf.path("bearerToken").asText(null);
        if ("bearer".equals(p.getAuthMode()) && bearer != null && !bearer.isBlank()) h.put("Authorization", "Bearer " + bearer);
        spec.set("headers", h);
        return spec;
    }

    private ToolPlugin loadPlugin(String spaceId, Long id) {
        ToolPlugin p = id == null || id == 0 ? null : pluginMapper.selectById(id);
        if (p == null || !Objects.equals(spaceId, p.getSpaceId())) throw new BizException("依赖的 MCP 源不存在或不属于当前空间");
        BizException.check("mcp".equals(p.getType()), "依赖只能选择 MCP 类型的工具源");
        return p;
    }

    private static int offset(int v) {
        BizException.check(v >= -31 && v <= 0, "业务日期偏移须在 -31 到 0 之间");
        return v;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
