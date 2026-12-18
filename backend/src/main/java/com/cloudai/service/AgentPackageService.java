package com.cloudai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cloudai.common.BizException;
import com.cloudai.common.Json;
import com.cloudai.entity.Agent;
import com.cloudai.entity.OpsEntities.MemoryStore;
import com.cloudai.entity.PluginEntities.Credential;
import com.cloudai.entity.PluginEntities.Hook;
import com.cloudai.entity.PluginEntities.Skill;
import com.cloudai.entity.PluginEntities.SkillVersion;
import com.cloudai.entity.PluginEntities.ToolPlugin;
import com.cloudai.mapper.Mappers.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Agent Package（.zip）导出 / 导入。
 * <pre>
 * manifest.json                包信息：格式、导出时间、包含的 Agent 与技能
 * agents/{identifier}.json     每个 Agent 一份：字段与旧版 .cloudai.json 相同，另带 refs（引用对象的名称，导入时按名称对应）
 * skills/{name}@{version}/     引用到的技能文件（导入到没有这个技能的空间时据此创建）
 * README.md                    给人看的说明
 * </pre>
 * 导出会自动带上 Agent 调用的 SubAgent（同空间、递归）。凭据的值、MCP 插件配置、记忆库内容、模型 Provider 都不在包里：
 * 导入时在目标空间里按名称找同名对象，找不到的写进提示，由用户手工补。凭据只在「同一空间、同 id 同名」时保留绑定，不按名称自动绑定。
 * 旧版单个 .json 也能导入（没有 refs 时只按 id 判断是否属于当前空间）。
 */
@Service
@RequiredArgsConstructor
public class AgentPackageService {
    public static final String FORMAT = "cloudai.package/v2";
    private static final int MAX_AGENTS = 50;
    private static final int MAX_ENTRIES = 5000;
    private static final long MAX_UNZIPPED = 200L * 1024 * 1024;
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final AgentMapper agentMapper;
    private final AgentService agentService;
    private final SkillMapper skillMapper;
    private final SkillVersionMapper skillVersionMapper;
    private final SkillService skillService;
    private final ToolPluginMapper pluginMapper;
    private final MemoryStoreMapper storeMapper;
    private final HookMapper hookMapper;
    private final CredentialMapper credentialMapper;
    private final ModelService modelService;
    private final Storage storage;

    public record Exported(String fileName, byte[] bytes) {}

    public record ImportResult(List<Map<String, Object>> agents, List<String> created, List<String> warnings) {}

    // ------------------------------------------------------------------ 导出

    public Exported export(String spaceId, List<String> ids) throws IOException {
        BizException.check(ids != null && !ids.isEmpty(), "请选择要导出的 Agent");
        Set<String> requested = new LinkedHashSet<>(ids);
        LinkedHashMap<String, Agent> agents = new LinkedHashMap<>();
        Deque<String> queue = new ArrayDeque<>(requested);
        while (!queue.isEmpty()) {
            String id = queue.poll();
            if (id == null || id.isBlank() || agents.containsKey(id)) continue;
            Agent a = agentMapper.selectById(id);
            if (a == null || !spaceId.equals(a.getSpaceId())) {
                if (requested.contains(id)) throw BizException.notFound("Agent");
                continue; // SubAgent 已删除或不在本空间：导入时按缺失处理
            }
            BizException.check(agents.size() < MAX_AGENTS, "一次最多导出 " + MAX_AGENTS + " 个 Agent（含它们调用的 SubAgent）");
            agents.put(id, a);
            for (JsonNode s : config(a).path("subAgents")) queue.add(s.path("agentId").asText(""));
        }

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ArrayNode manifestAgents = Json.arr();
        Map<String, ObjectNode> bundled = new LinkedHashMap<>();
        Map<String, Set<String>> notIncluded = new LinkedHashMap<>();
        try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
            for (Agent a : agents.values()) {
                JsonNode cfg = config(a);
                ObjectNode refs = Json.obj();
                refs.set("skills", skillRefs(spaceId, cfg, zos, bundled));
                refs.set("mcpServers", mcpRefs(cfg, notIncluded));
                refs.set("memoryStores", storeRefs(cfg, notIncluded));
                refs.set("hooks", hookRefs(cfg, notIncluded));
                refs.set("credentials", credentialRefs(cfg, notIncluded));
                ArrayNode subs = Json.arr();
                for (JsonNode s : cfg.path("subAgents")) {
                    String sid = s.path("agentId").asText("");
                    Agent sa = agents.get(sid);
                    ObjectNode r = Json.obj().put("agentId", sid).put("bundled", sa != null);
                    if (sa != null) r.put("identifier", sa.getIdentifier()).put("name", sa.getName());
                    else r.put("missing", true);
                    subs.add(r);
                }
                refs.set("subAgents", subs);
                ArrayNode models = Json.arr();
                String primary = cfg.path("model").path("primary").asText("");
                if (!primary.isBlank()) models.add(primary);
                for (JsonNode fb : cfg.path("model").path("fallbacks")) if (!fb.asText("").isBlank()) models.add(fb.asText());
                refs.set("models", models);
                models.forEach(m -> notIncluded.computeIfAbsent("模型（只记录了 Provider 标识 / 模型 ID）", k -> new LinkedHashSet<>()).add(m.asText()));

                ObjectNode pkg = Json.obj();
                pkg.put("format", "cloudai.agent/v1"); // 与旧版单文件 .json 字段一致，单独拿出来也能导入
                pkg.put("id", a.getId());
                pkg.put("name", a.getName());
                pkg.put("identifier", a.getIdentifier());
                pkg.put("description", a.getDescription());
                pkg.put("avatar", a.getAvatar());
                pkg.put("groupName", a.getGroupName());
                pkg.put("version", a.getVersion());
                pkg.set("config", cfg);
                pkg.set("refs", refs);
                String file = "agents/" + a.getIdentifier() + ".json";
                put(zos, file, Json.M.writerWithDefaultPrettyPrinter().writeValueAsBytes(pkg));
                manifestAgents.add(Json.obj().put("identifier", a.getIdentifier()).put("name", a.getName())
                        .put("file", file).put("main", requested.contains(a.getId())));
            }
            ObjectNode manifest = Json.obj();
            manifest.put("format", FORMAT);
            manifest.put("exportedAt", LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
            manifest.set("agents", manifestAgents);
            ArrayNode skills = Json.arr();
            bundled.values().forEach(skills::add);
            manifest.set("skills", skills);
            put(zos, "manifest.json", Json.M.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest));
            put(zos, "README.md", readme(agents.values(), requested, bundled.values(), notIncluded).getBytes(StandardCharsets.UTF_8));
        }
        String fn = requested.size() == 1
                ? agents.get(requested.iterator().next()).getIdentifier() + ".cloudai.zip"
                : "cloudai-agents-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")) + ".zip";
        return new Exported(fn, bos.toByteArray());
    }

    private ArrayNode skillRefs(String spaceId, JsonNode cfg, ZipOutputStream zos, Map<String, ObjectNode> bundled) throws IOException {
        ArrayNode out = Json.arr();
        for (JsonNode ref : cfg.path("skills")) {
            String skillId = ref.path("skillId").asText("");
            ObjectNode r = Json.obj().put("skillId", skillId);
            Skill s = skillId.isBlank() ? null : skillMapper.selectById(skillId);
            if (s == null) {
                out.add(r.put("missing", true));
                continue;
            }
            String ver = ref.path("version").asText("");
            if (ver.isBlank() || "latest".equals(ver)) ver = s.getCurrentVersion();
            r.put("name", s.getName()).put("version", ver);
            String finalVer = ver;
            SkillVersion sv = skillVersionMapper.selectOne(new LambdaQueryWrapper<SkillVersion>()
                    .eq(SkillVersion::getSkillId, s.getId()).eq(SkillVersion::getVersion, finalVer));
            boolean accessible = spaceId.equals(s.getSpaceId()) || contains(s.getSharedSpaces(), spaceId);
            Path dir = sv == null ? null : storage.abs(sv.getDirPath());
            if (!accessible || dir == null || !Files.isDirectory(dir)) {
                out.add(r.put("missing", true));
                continue;
            }
            String path = "skills/" + Storage.safe(s.getName()) + "@" + Storage.safe(ver);
            if (!bundled.containsKey(path)) {
                writeDir(zos, dir, path);
                bundled.put(path, Json.obj().put("name", s.getName()).put("version", ver).put("path", path)
                        .put("description", Objects.toString(s.getDescription(), "")));
            }
            out.add(r.put("path", path));
        }
        return out;
    }

    private ArrayNode mcpRefs(JsonNode cfg, Map<String, Set<String>> notIncluded) {
        ArrayNode out = Json.arr();
        for (JsonNode ref : cfg.path("mcpServers")) {
            long id = ref.path("pluginId").asLong(0);
            ToolPlugin p = id > 0 ? pluginMapper.selectById(id) : null;
            ObjectNode r = Json.obj().put("pluginId", id);
            if (p == null) r.put("missing", true);
            else {
                r.put("name", p.getName()).put("type", p.getType());
                notIncluded.computeIfAbsent("MCP / OpenAPI 插件（只记录了名称，配置和请求头不导出）", k -> new LinkedHashSet<>()).add(p.getName());
            }
            out.add(r);
        }
        return out;
    }

    private ArrayNode storeRefs(JsonNode cfg, Map<String, Set<String>> notIncluded) {
        ArrayNode out = Json.arr();
        for (JsonNode ref : cfg.path("memoryStores")) {
            String id = ref.path("storeId").asText("");
            MemoryStore ms = id.isBlank() ? null : storeMapper.selectById(id);
            ObjectNode r = Json.obj().put("storeId", id);
            if (ms == null) r.put("missing", true);
            else {
                r.put("name", ms.getName());
                notIncluded.computeIfAbsent("记忆库 / 知识库（只记录了名称，内容不导出）", k -> new LinkedHashSet<>()).add(ms.getName());
            }
            out.add(r);
        }
        return out;
    }

    private ArrayNode hookRefs(JsonNode cfg, Map<String, Set<String>> notIncluded) {
        ArrayNode out = Json.arr();
        for (JsonNode hid : cfg.path("hooks")) {
            long id = hid.asLong(0);
            Hook h = id > 0 ? hookMapper.selectById(id) : null;
            ObjectNode r = Json.obj().put("id", id);
            if (h == null) r.put("missing", true);
            else {
                r.put("name", h.getName());
                notIncluded.computeIfAbsent("Hook（只记录了名称）", k -> new LinkedHashSet<>()).add(h.getName());
            }
            out.add(r);
        }
        return out;
    }

    private ArrayNode credentialRefs(JsonNode cfg, Map<String, Set<String>> notIncluded) {
        Set<Long> ids = new LinkedHashSet<>();
        for (JsonNode ev : cfg.path("envVars")) if (ev.hasNonNull("credentialId")) ids.add(ev.get("credentialId").asLong());
        for (JsonNode cli : cfg.path("cliPlugins")) if (cli.hasNonNull("credentialId")) ids.add(cli.get("credentialId").asLong());
        ArrayNode out = Json.arr();
        for (Long id : ids) {
            Credential c = credentialMapper.selectById(id);
            ObjectNode r = Json.obj().put("id", id);
            if (c == null) r.put("missing", true);
            else {
                r.put("name", c.getName()).put("type", c.getType());
                notIncluded.computeIfAbsent("凭据（只记录了名称，值不导出）", k -> new LinkedHashSet<>()).add(c.getName());
            }
            out.add(r);
        }
        return out;
    }

    private String readme(Collection<Agent> agents, Set<String> requested, Collection<ObjectNode> skills, Map<String, Set<String>> notIncluded) {
        StringBuilder sb = new StringBuilder("# CloudAI Agent Package\n\n");
        sb.append("导出时间：").append(LocalDateTime.now().format(TS)).append("\n\n## 包含的 Agent\n\n");
        for (Agent a : agents) {
            sb.append("- ").append(a.getName()).append("（`").append(a.getIdentifier()).append("`，v").append(a.getVersion()).append("）")
                    .append(requested.contains(a.getId()) ? "" : "：作为 SubAgent 一起导出").append("\n");
        }
        sb.append("\n## 包含的技能文件\n\n");
        if (skills.isEmpty()) sb.append("- 无\n");
        for (ObjectNode s : skills) sb.append("- ").append(s.path("name").asText()).append(" ").append(s.path("version").asText()).append("\n");
        sb.append("\n## 没有包含的（导入后可能要手工处理）\n\n");
        if (notIncluded.isEmpty()) sb.append("- 无\n");
        notIncluded.forEach((k, v) -> sb.append("- ").append(k).append("：").append(String.join("、", v)).append("\n"));
        sb.append("""

                导入时会在目标空间里按名称找同名的插件、记忆库、Hook 和 SubAgent；找不到的会去掉并在导入结果里列出。\
                技能在目标空间没有时，按包里的文件新建。凭据不会按名称自动绑定，换了空间要重新选择。\
                模型在目标空间没有时改用空间默认模型。

                ## 怎么导入

                在 CloudAI「智能体」页点「导入 Package」，选择这个 .zip 文件。
                """);
        return sb.toString();
    }

    private static void writeDir(ZipOutputStream zos, Path root, String prefix) throws IOException {
        try (Stream<Path> w = Files.walk(root)) {
            for (Path p : w.filter(Files::isRegularFile).sorted().toList()) {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (".version".equals(rel)) continue; // 保存技能时自动生成
                zos.putNextEntry(new ZipEntry(prefix + "/" + rel));
                Files.copy(p, zos);
                zos.closeEntry();
            }
        }
    }

    private static void put(ZipOutputStream zos, String name, byte[] bytes) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(bytes);
        zos.closeEntry();
    }

    // ------------------------------------------------------------------ 导入

    /** 导入 .zip（v2）或旧版单个 .json；一个包里有多个 Agent 时全部导入，包内的 SubAgent 引用改成新建的 Agent */
    @Transactional
    public ImportResult importPackage(String sid, long uid, byte[] bytes) throws IOException {
        BizException.check(bytes != null && bytes.length > 0, "文件是空的");
        Ctx ctx = new Ctx(sid, uid);
        List<ObjectNode> pkgs = new ArrayList<>();
        Set<String> mains = new HashSet<>();
        if (bytes.length > 3 && bytes[0] == 'P' && bytes[1] == 'K') {
            ctx.files = stripRoot(unzip(bytes));
            byte[] mf = ctx.files.get("manifest.json");
            if (mf != null) {
                JsonNode m = readJson(mf);
                for (JsonNode a : m.path("agents")) if (a.path("main").asBoolean(false)) mains.add(a.path("identifier").asText());
            }
            for (var e : ctx.files.entrySet()) {
                String k = e.getKey();
                if (k.startsWith("agents/") && k.endsWith(".json") && k.indexOf('/', 7) < 0) pkgs.add(readAgent(e.getValue()));
            }
            if (pkgs.isEmpty()) { // zip 里直接放了旧版 .json
                for (var e : ctx.files.entrySet()) {
                    if (e.getKey().endsWith(".json") && !e.getKey().contains("/") && !"manifest.json".equals(e.getKey())) pkgs.add(readAgent(e.getValue()));
                }
            }
            BizException.check(!pkgs.isEmpty(), "压缩包里没有找到 Agent（应包含 agents/*.json），不是 CloudAI 导出的 Agent Package");
        } else {
            pkgs.add(readAgent(bytes));
        }
        BizException.check(pkgs.size() <= MAX_AGENTS, "一个包最多导入 " + MAX_AGENTS + " 个 Agent");
        if (mains.isEmpty()) pkgs.forEach(p -> mains.add(p.path("identifier").asText()));

        for (ObjectNode p : pkgs) {
            String oldId = p.path("id").asText("");
            if (!oldId.isBlank()) ctx.byOldId.put(oldId, p);
        }
        // 主 Agent 先导入（它们调用的 SubAgent 会在递归里先建好），保证导入结果里主 Agent 排在前面
        pkgs.sort(Comparator.comparing((ObjectNode p) -> mains.contains(p.path("identifier").asText()) ? 0 : 1));
        List<Map<String, Object>> out = new ArrayList<>();
        for (ObjectNode p : pkgs) importOne(p, ctx);
        for (Agent a : ctx.createdAgents) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.getId());
            m.put("name", a.getName());
            m.put("identifier", a.getIdentifier());
            m.put("main", mains.contains(ctx.originalIdentifier.get(a.getId())));
            out.add(m);
        }
        out.sort(Comparator.comparing(m -> Boolean.TRUE.equals(m.get("main")) ? 0 : 1));
        return new ImportResult(out, ctx.created, new ArrayList<>(ctx.warnings));
    }

    private Agent importOne(ObjectNode p, Ctx ctx) throws IOException {
        String oldId = p.path("id").asText("");
        if (!oldId.isBlank() && ctx.createdByOldId.containsKey(oldId)) return ctx.createdByOldId.get(oldId);
        if (!oldId.isBlank()) ctx.visiting.add(oldId);
        String name = p.path("name").asText("导入的 Agent");
        String label = "「" + name + "」";
        ObjectNode cfg = p.get("config").isObject() ? (ObjectNode) p.get("config").deepCopy() : Json.obj();
        JsonNode refs = p.path("refs");

        // SubAgent：包里带了的先导入（拿到新 id）；没带的在本空间按 id / 英文标识找
        ArrayNode subs = Json.arr();
        for (JsonNode s : cfg.path("subAgents")) {
            String ref = s.path("agentId").asText("");
            ObjectNode copy = s.deepCopy();
            if (ctx.byOldId.containsKey(ref)) {
                if (ctx.visiting.contains(ref)) {
                    ctx.warn(label + "：和包里的 SubAgent 互相调用，已去掉这条循环引用");
                    continue;
                }
                copy.put("agentId", importOne(ctx.byOldId.get(ref), ctx).getId());
                subs.add(copy);
                continue;
            }
            JsonNode r = findRef(refs.path("subAgents"), "agentId", ref);
            String ident = text(r, "identifier");
            Agent ex = ref.isBlank() ? null : agentMapper.selectById(ref);
            if (ex != null && ctx.sid.equals(ex.getSpaceId()) && (ident == null || ident.equals(ex.getIdentifier()))) {
                subs.add(copy);
                continue;
            }
            Agent same = ident == null ? null : agentMapper.selectOne(new LambdaQueryWrapper<Agent>()
                    .eq(Agent::getSpaceId, ctx.sid).eq(Agent::getIdentifier, ident).last("limit 1"));
            if (same != null) {
                copy.put("agentId", same.getId());
                subs.add(copy);
                continue;
            }
            ctx.warn(label + "：调用的 SubAgent「" + Objects.requireNonNullElse(text(r, "name"), ref) + "」本空间没有，已去掉");
        }
        cfg.set("subAgents", subs);

        remapSkills(cfg, refs, ctx, label);
        remapPlugins(cfg, refs, ctx, label);
        remapStores(cfg, refs, ctx, label);
        remapHooks(cfg, refs, ctx, label);
        remapCredentials(cfg, refs, ctx, label);
        remapModels(cfg, ctx, label);

        String ident = p.path("identifier").asText("agent");
        Agent a = agentService.create(ctx.sid, ctx.uid, name, uniqueIdentifier(ctx.sid, ident), text(p, "description"),
                text(p, "avatar"), text(p, "groupName"), cfg);
        if (!oldId.isBlank()) {
            ctx.createdByOldId.put(oldId, a);
            ctx.visiting.remove(oldId);
        }
        ctx.createdAgents.add(a);
        ctx.originalIdentifier.put(a.getId(), ident);
        return a;
    }

    private void remapSkills(ObjectNode cfg, JsonNode refs, Ctx ctx, String label) {
        ArrayNode out = Json.arr();
        for (JsonNode s : cfg.path("skills")) {
            String skillId = s.path("skillId").asText("");
            JsonNode r = findRef(refs.path("skills"), "skillId", skillId);
            String name = text(r, "name");
            ObjectNode copy = s.deepCopy();
            Skill ex = skillId.isBlank() ? null : skillMapper.selectById(skillId);
            if (ex != null && "active".equals(ex.getStatus()) && (ctx.sid.equals(ex.getSpaceId()) || contains(ex.getSharedSpaces(), ctx.sid))
                    && (name == null || name.equals(ex.getName()))) {
                out.add(copy);
                continue;
            }
            if (name == null) {
                ctx.warn(label + "：引用的技能 " + skillId + " 本空间没有，已去掉");
                continue;
            }
            Skill same = skillMapper.selectOne(new LambdaQueryWrapper<Skill>().eq(Skill::getSpaceId, ctx.sid).eq(Skill::getName, name).last("limit 1"));
            if (same != null) {
                copy.put("skillId", same.getId());
                String ver = s.path("version").asText("");
                if (!ver.isBlank() && !"latest".equals(ver) && skillVersionMapper.selectCount(new LambdaQueryWrapper<SkillVersion>()
                        .eq(SkillVersion::getSkillId, same.getId()).eq(SkillVersion::getVersion, ver)) == 0) {
                    copy.put("version", "latest");
                    ctx.warn(label + "：本空间已有同名技能「" + name + "」但没有 " + ver + " 版本，改用它的当前版本 " + same.getCurrentVersion());
                }
                out.add(copy);
                continue;
            }
            String path = Objects.requireNonNullElse(text(r, "path"), "");
            Skill created = ctx.createdSkills.get(path);
            if (created == null) {
                Map<String, byte[]> files = ctx.skillFiles(path);
                if (files.isEmpty()) {
                    ctx.warn(label + "：引用的技能「" + name + "」本空间没有，包里也没有它的文件，已去掉");
                    continue;
                }
                try {
                    created = skillService.save(ctx.sid, ctx.uid, skillService.parse(files), name, text(r, "version"), null, null, null);
                } catch (BizException | IOException e) {
                    ctx.warn(label + "：技能「" + name + "」新建失败（" + e.getMessage() + "），已去掉");
                    continue;
                }
                ctx.createdSkills.put(path, created);
                ctx.created.add("技能「" + name + "」" + created.getCurrentVersion());
            }
            copy.put("skillId", created.getId());
            out.add(copy);
        }
        cfg.set("skills", out);
    }

    private void remapPlugins(ObjectNode cfg, JsonNode refs, Ctx ctx, String label) {
        ArrayNode out = Json.arr();
        for (JsonNode m : cfg.path("mcpServers")) {
            long id = m.path("pluginId").asLong(0);
            String name = text(findRef(refs.path("mcpServers"), "pluginId", String.valueOf(id)), "name");
            ToolPlugin ex = id > 0 ? pluginMapper.selectById(id) : null;
            if (ex != null && ctx.sid.equals(ex.getSpaceId()) && (name == null || name.equals(ex.getName()))) {
                out.add(m);
                continue;
            }
            ToolPlugin same = name == null ? null : pluginMapper.selectOne(new LambdaQueryWrapper<ToolPlugin>()
                    .eq(ToolPlugin::getSpaceId, ctx.sid).eq(ToolPlugin::getName, name).last("limit 1"));
            if (same != null) {
                out.add(((ObjectNode) m.deepCopy()).put("pluginId", same.getId()));
                continue;
            }
            ctx.warn(label + "：MCP 插件「" + Objects.requireNonNullElse(name, "#" + id) + "」本空间没有，已去掉；在「插件」里添加后到 Agent 里重新勾选");
        }
        cfg.set("mcpServers", out);
    }

    private void remapStores(ObjectNode cfg, JsonNode refs, Ctx ctx, String label) {
        ArrayNode out = Json.arr();
        for (JsonNode m : cfg.path("memoryStores")) {
            String id = m.path("storeId").asText("");
            String name = text(findRef(refs.path("memoryStores"), "storeId", id), "name");
            MemoryStore ex = id.isBlank() ? null : storeMapper.selectById(id);
            if (ex != null && ctx.sid.equals(ex.getSpaceId()) && (name == null || name.equals(ex.getName()))) {
                out.add(m);
                continue;
            }
            MemoryStore same = name == null ? null : storeMapper.selectOne(new LambdaQueryWrapper<MemoryStore>()
                    .eq(MemoryStore::getSpaceId, ctx.sid).eq(MemoryStore::getName, name).last("limit 1"));
            if (same != null) {
                out.add(((ObjectNode) m.deepCopy()).put("storeId", same.getId()));
                continue;
            }
            ctx.warn(label + "：记忆库「" + Objects.requireNonNullElse(name, id) + "」本空间没有，已去掉");
        }
        cfg.set("memoryStores", out);
    }

    private void remapHooks(ObjectNode cfg, JsonNode refs, Ctx ctx, String label) {
        ArrayNode out = Json.arr();
        for (JsonNode hid : cfg.path("hooks")) {
            long id = hid.asLong(0);
            String name = text(findRef(refs.path("hooks"), "id", String.valueOf(id)), "name");
            Hook ex = id > 0 ? hookMapper.selectById(id) : null;
            if (ex != null && ctx.sid.equals(ex.getSpaceId()) && (name == null || name.equals(ex.getName()))) {
                out.add(id);
                continue;
            }
            Hook same = name == null ? null : hookMapper.selectOne(new LambdaQueryWrapper<Hook>()
                    .eq(Hook::getSpaceId, ctx.sid).eq(Hook::getName, name).last("limit 1"));
            if (same != null) {
                out.add(same.getId());
                continue;
            }
            ctx.warn(label + "：Hook「" + Objects.requireNonNullElse(name, "#" + id) + "」本空间没有，已去掉");
        }
        cfg.set("hooks", out);
    }

    /** 凭据不按名称自动绑定：只有同一空间里 id 和名称都对得上才保留，其余解除绑定并提示 */
    private void remapCredentials(ObjectNode cfg, JsonNode refs, Ctx ctx, String label) {
        for (String key : List.of("envVars", "cliPlugins")) {
            for (JsonNode n : cfg.path(key)) {
                if (!(n instanceof ObjectNode o) || !o.hasNonNull("credentialId")) continue;
                long id = o.get("credentialId").asLong();
                String name = text(findRef(refs.path("credentials"), "id", String.valueOf(id)), "name");
                Credential c = credentialMapper.selectById(id);
                if (c != null && ctx.sid.equals(c.getSpaceId()) && (name == null || name.equals(c.getName()))) continue;
                o.remove("credentialId");
                String what = "envVars".equals(key) ? "环境变量「" + o.path("name").asText("") + "」" : "CLI 插件「" + o.path("label").asText(o.path("type").asText("")) + "」";
                ctx.warn(label + "：" + what + "绑定的凭据「" + Objects.requireNonNullElse(name, "#" + id) + "」没有自动绑定，请到 Agent 里重新选择");
            }
        }
    }

    private void remapModels(ObjectNode cfg, Ctx ctx, String label) {
        if (!(cfg.path("model") instanceof ObjectNode mc)) return;
        String primary = mc.path("primary").asText("");
        if (!primary.isBlank() && !modelAvailable(ctx.sid, primary)) {
            mc.putNull("primary");
            ctx.warn(label + "：模型 " + primary + " 本空间没有配置，改用空间默认模型");
        }
        if (mc.path("fallbacks").isArray()) {
            ArrayNode fbs = Json.arr();
            for (JsonNode fb : mc.path("fallbacks")) {
                if (modelAvailable(ctx.sid, fb.asText(""))) fbs.add(fb);
                else ctx.warn(label + "：备用模型 " + fb.asText("") + " 本空间没有配置，已去掉");
            }
            mc.set("fallbacks", fbs);
        }
    }

    private boolean modelAvailable(String sid, String ref) {
        try {
            modelService.resolve(sid, ref);
            return true;
        } catch (BizException e) {
            return false;
        }
    }

    public String uniqueIdentifier(String sid, String base) {
        String b = (base == null ? "" : base).replaceAll("[^a-zA-Z0-9_\\-]", "-");
        if (b.isEmpty() || !Character.isLetter(b.charAt(0))) b = "a-" + b;
        b = b.length() > 50 ? b.substring(0, 50) : b;
        String cand = b;
        for (int i = 2; agentMapper.selectCount(new LambdaQueryWrapper<Agent>().eq(Agent::getSpaceId, sid).eq(Agent::getIdentifier, cand)) > 0; i++) {
            cand = b + "-" + i;
        }
        return cand;
    }

    // ------------------------------------------------------------------ 辅助

    private static final class Ctx {
        final String sid;
        final long uid;
        Map<String, byte[]> files = Map.of();
        final Map<String, ObjectNode> byOldId = new LinkedHashMap<>();
        final Map<String, Agent> createdByOldId = new HashMap<>();
        final Map<String, String> originalIdentifier = new HashMap<>();
        final Set<String> visiting = new HashSet<>();
        final List<Agent> createdAgents = new ArrayList<>();
        final Map<String, Skill> createdSkills = new HashMap<>();
        final List<String> created = new ArrayList<>();
        final LinkedHashSet<String> warnings = new LinkedHashSet<>();

        Ctx(String sid, long uid) {
            this.sid = sid;
            this.uid = uid;
        }

        void warn(String s) {
            warnings.add(s);
        }

        Map<String, byte[]> skillFiles(String path) {
            Map<String, byte[]> out = new LinkedHashMap<>();
            if (path == null || path.isBlank()) return out;
            String prefix = path.endsWith("/") ? path : path + "/";
            files.forEach((k, v) -> {
                if (k.startsWith(prefix) && k.length() > prefix.length() && !k.endsWith("/.version")) out.put(k.substring(prefix.length()), v);
            });
            return out;
        }
    }

    private JsonNode config(Agent a) {
        return a.getConfig() == null ? Json.obj() : a.getConfig();
    }

    private static ObjectNode readAgent(byte[] bytes) {
        JsonNode n = readJson(bytes);
        BizException.check(n instanceof ObjectNode && n.has("config") && n.has("identifier"), "不是有效的 CloudAI Agent Package");
        return (ObjectNode) n;
    }

    private static JsonNode readJson(byte[] bytes) {
        try {
            return Json.M.readTree(bytes);
        } catch (IOException e) {
            throw new BizException("不是有效的 CloudAI Agent Package（JSON 解析失败）");
        }
    }

    private static Map<String, byte[]> unzip(byte[] bytes) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        long total = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String n = clean(e.getName());
                if (n == null) continue;
                BizException.check(out.size() < MAX_ENTRIES, "压缩包里的文件太多（超过 " + MAX_ENTRIES + " 个）");
                byte[] b = zis.readNBytes((int) Math.min(MAX_UNZIPPED - total + 1, Integer.MAX_VALUE - 8));
                total += b.length;
                BizException.check(total <= MAX_UNZIPPED, "压缩包解压后超过 200MB");
                out.put(n, b);
            }
        } catch (IllegalArgumentException e) {
            throw new BizException("压缩包读取失败：" + e.getMessage());
        } catch (java.util.zip.ZipException | java.io.EOFException e) {
            throw new BizException("压缩包已损坏，无法读取，请重新导出后再导入");
        }
        BizException.check(!out.isEmpty(), "压缩包是空的或已损坏，请重新导出后再导入");
        return out;
    }

    /** 防 zip-slip，过滤系统文件 */
    private static String clean(String raw) {
        if (raw == null) return null;
        String n = raw.replace('\\', '/');
        while (n.startsWith("/")) n = n.substring(1);
        if (n.contains("../") || n.startsWith("..")) return null;
        if (n.startsWith("__MACOSX/") || n.endsWith(".DS_Store") || n.contains("/.git/") || n.startsWith(".git/")) return null;
        return n.isBlank() ? null : n;
    }

    /** 用户把解压后的文件夹重新打包时，所有文件会多一层目录：去掉它 */
    private static Map<String, byte[]> stripRoot(Map<String, byte[]> in) {
        if (in.containsKey("manifest.json") || in.keySet().stream().anyMatch(k -> k.startsWith("agents/"))) return in;
        String root = null;
        for (String k : in.keySet()) {
            int i = k.indexOf('/');
            if (i < 0) return in;
            String r = k.substring(0, i);
            if (root == null) root = r;
            else if (!root.equals(r)) return in;
        }
        Map<String, byte[]> out = new LinkedHashMap<>();
        int len = root.length() + 1;
        in.forEach((k, v) -> out.put(k.substring(len), v));
        return out;
    }

    private static JsonNode findRef(JsonNode arr, String field, String value) {
        if (arr != null && value != null) for (JsonNode n : arr) if (value.equals(n.path(field).asText(null))) return n;
        return Json.obj();
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() || v.asText("").isBlank() ? null : v.asText();
    }

    private static boolean contains(JsonNode arr, String v) {
        if (arr == null) return false;
        for (JsonNode n : arr) if (v.equals(n.asText())) return true;
        return false;
    }
}
