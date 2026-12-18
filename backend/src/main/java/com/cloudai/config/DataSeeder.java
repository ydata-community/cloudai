package com.cloudai.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cloudai.auth.Perm;
import com.cloudai.common.Json;
import com.cloudai.entity.SpaceRole;
import com.cloudai.mapper.CoreMappers.SpaceRoleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** 启动时初始化系统角色、系统运行环境和 data 目录 */
@Slf4j
@Component
@Order(1)
@RequiredArgsConstructor
public class DataSeeder implements ApplicationRunner {
    private final SpaceRoleMapper roleMapper;
    private final JdbcTemplate jdbc;
    private final AppProperties props;

    @Override
    public void run(ApplicationArguments args) throws Exception {
        migrate();
        seedRole("owner", "所有者", "空间所有者，拥有全部权限", Perm.ownerPerms());
        seedRole("admin", "管理员", "管理空间资源与成员", Perm.adminPerms());
        seedRole("member", "成员", "可创建和使用 Agent 等资源", Perm.memberPerms());
        seedRole("guest", "访客", "只读，可使用会话", Perm.guestPerms());

        Integer envs = jdbc.queryForObject("SELECT COUNT(*) FROM runtime_env WHERE is_system = 1", Integer.class);
        if (envs != null && envs == 0) {
            jdbc.update("""
                INSERT INTO runtime_env (space_id, name, description, is_system, platform_only, template, usage_type,
                  resource_group, prewarm, network_policy, packages, metadata, version, status)
                VALUES (NULL, 'cloudai-cli-runtime', '支持 agent-cli，内置 Bash/文件工具与 Python 依赖', 1, 1, 'cloudai-cli-runtime', 'agent',
                  'local', 2, 'default', ?, ?, 1, 'available')""",
                    Json.write(List.of(
                            pkg("pip", "PyYAML"), pkg("pip", "openpyxl"), pkg("pip", "duckdb"), pkg("pip", "pandas"),
                            pkg("npm", "@anthropic-ai/claude-code"))),
                    Json.write(List.of(meta("system.cfg/sandbox-type", "agent-runtime", true),
                            meta("runtime-csi", "enabled", false), meta("space-default-env", "true", false))));
            jdbc.update("""
                INSERT INTO runtime_env (space_id, name, description, is_system, platform_only, template, usage_type,
                  resource_group, prewarm, network_policy, packages, metadata, version, status)
                VALUES (NULL, 'cloudai-sandbox-default', '默认沙箱环境，本地隔离工作目录', 1, 1, 'cloudai-sandbox-default', 'sandbox',
                  'local', 3, 'default', ?, ?, 1, 'available')""",
                    Json.write(List.of(pkg("pip", "requests"), pkg("pip", "pandas"), pkg("apt", "curl"), pkg("apt", "git"))),
                    Json.write(List.of(meta("system.cfg/sandbox-type", "sandbox", true))));
        }

        for (String d : List.of("skills", "files", "memory", "agents", "workspaces")) {
            Files.createDirectories(props.dataRoot().resolve(d));
        }
        log.info("CloudAI data dir: {}", props.dataRoot());
    }

    /**
     * 存量库升级：schema.sql 只有 CREATE TABLE IF NOT EXISTS，已存在的表不会自动加列，
     * 这里按 information_schema 判断后补列（MySQL 8.0 不支持 ADD COLUMN IF NOT EXISTS），可重复执行。
     */
    private void migrate() {
        if (addColumn("file_info", "agent_id", "VARCHAR(36) NULL COMMENT '所属 Agent（文件中心按 Agent 筛选；会话删除后仍保留）' AFTER session_id")) {
            jdbc.execute("ALTER TABLE file_info ADD KEY idx_space_agent (space_id, agent_id)");
        }
        // 历史文件按所属会话回填 Agent
        int filled = jdbc.update("UPDATE file_info f JOIN chat_session s ON f.session_id = s.id SET f.agent_id = s.agent_id WHERE f.agent_id IS NULL");
        if (filled > 0) log.info("file_info.agent_id backfilled: {}", filled);
        addColumn("schedule_task", "merge_session_id", "VARCHAR(36) NULL COMMENT 'Agent 选择「所有沟通放入同一个对话」时复用的会话' AFTER last_run_at");
        addColumn("sys_user", "ui_prefs", "TEXT NULL COMMENT '外观设置（主题、配色、导航，JSON）' AFTER avatar");
        // 定时任务上游依赖（Heart / DataWorks 等外部平台任务，经 MCP 源检查）
        addColumn("schedule_task", "dependencies", "JSON NULL COMMENT '上游依赖配置 {mode, items:[{platform, pluginId, taskKey, bizdateOffset}], ...}' AFTER receivers");
        addColumn("schedule_run", "bizdate", "VARCHAR(10) NULL COMMENT '业务日期 yyyy-MM-dd' AFTER planned_at");
        addColumn("schedule_run", "dep_state", "JSON NULL COMMENT '最近一次依赖检查结果' AFTER status");
        addColumn("schedule_run", "deadline_at", "DATETIME(3) NULL COMMENT '等待上游的截止时间' AFTER dep_state");
        if (addColumn("schedule_run", "next_check_at", "DATETIME(3) NULL COMMENT '下次检查上游的时间' AFTER dep_state")) {
            jdbc.execute("ALTER TABLE schedule_run ADD KEY idx_dep_check (status, next_check_at)");
        }
        // 评测支持上传文档解析成评测用例（eval_case 表由 schema.sql 建）
        addColumn("eval_task", "source_type", "VARCHAR(16) NOT NULL DEFAULT 'sessions' COMMENT '评测数据来源：sessions=Agent 执行记录；dataset=评测用例' AFTER agent_ids");
        addColumn("eval_result", "case_id", "BIGINT NULL COMMENT '用例评测：评测用例 id' AFTER session_last_event_at");
        addColumn("eval_result", "case_data", "JSON NULL COMMENT '用例评测：执行时的用例快照' AFTER case_id");
        // 人工打标支持上传文档（annotation_dataset / annotation_item 表由 schema.sql 建）
        if (addColumn("eval_annotation", "item_id", "BIGINT NULL COMMENT '上传文档打标：打标数据 id' AFTER eval_result_id")) {
            jdbc.execute("ALTER TABLE eval_annotation ADD KEY idx_item (item_id)");
        }
        makeNullable("eval_annotation", "session_id", "VARCHAR(36) NULL COMMENT '上传文档打标时为空'");
    }

    private boolean addColumn(String table, String column, String definition) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?",
                Integer.class, table, column);
        if (n != null && n > 0) return false;
        jdbc.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        log.info("schema migrated: {}.{} added", table, column);
        return true;
    }

    private void makeNullable(String table, String column, String definition) {
        List<String> n = jdbc.queryForList(
                "SELECT IS_NULLABLE FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?",
                String.class, table, column);
        if (n.isEmpty() || !"NO".equals(n.get(0))) return;
        jdbc.execute("ALTER TABLE " + table + " MODIFY COLUMN " + column + " " + definition);
        log.info("schema migrated: {}.{} now nullable", table, column);
    }

    private void seedRole(String code, String name, String desc, Set<String> perms) {
        SpaceRole r = roleMapper.selectOne(new LambdaQueryWrapper<SpaceRole>().isNull(SpaceRole::getSpaceId).eq(SpaceRole::getCode, code));
        var arr = Json.arr();
        new TreeSet<>(perms).forEach(arr::add);
        if (r == null) {
            r = new SpaceRole();
            r.setCode(code);
            r.setName(name);
            r.setDescription(desc);
            r.setPermissions(arr);
            r.setIsSystem(true);
            roleMapper.insert(r);
        } else {
            // 系统角色权限随版本更新
            r.setPermissions(arr);
            roleMapper.updateById(r);
        }
    }

    private static java.util.Map<String, Object> pkg(String manager, String name) {
        return java.util.Map.of("manager", manager, "name", name, "version", "latest");
    }

    private static java.util.Map<String, Object> meta(String k, String v, boolean system) {
        return java.util.Map.of("key", k, "value", v, "system", system);
    }
}
