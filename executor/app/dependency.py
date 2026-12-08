"""
定时任务上游依赖检查：通过空间内注册的 MCP 源查询外部平台任务实例，统一成同一种状态。

统一状态：
- ready      上游该业务日期的实例 SUCCESS（只认 SUCCESS，SKIPPED 不算）
- waiting    实例未生成 / 排队 / 运行中
- failed     实例失败、被杀或被跳过，且没有可接受的重跑成功
- error      配置或连接问题（插件不可用、任务编码冲突、返回无法解析），后端继续等待并记录原因

新平台：实现 Adapter.check 并注册到 ADAPTERS，不改 agent._dispatch。
"""
from __future__ import annotations

import json
from datetime import datetime
from typing import Any
from zoneinfo import ZoneInfo

from .mcp import MCPClient


def result(state: str, detail: str = "", instance_id: Any = None, raw_status: str | None = None) -> dict:
    return {"state": state, "detail": detail, "instanceId": instance_id, "rawStatus": raw_status}


async def _call_json(client: MCPClient, tool: str, args: dict) -> tuple[bool, Any, str]:
    """调用 MCP 工具，优先取 JSON（resource / structuredContent / 可解析的文本），返回 (ok, data, 原始文本)"""
    res = await client.request("tools/call", {"name": tool, "arguments": args})
    ok = not res.get("isError", False)
    texts: list[str] = []
    data: Any = res.get("structuredContent")
    for c in res.get("content") or []:
        if c.get("type") == "resource":
            r = c.get("resource") or {}
            t = r.get("text") or ""
            texts.append(t)
            if data is None and "json" in (r.get("mimeType") or ""):
                try:
                    data = json.loads(t)
                except Exception:
                    pass
        elif c.get("type") == "text":
            texts.append(c.get("text") or "")
    if data is None:
        for t in texts:
            s = t.strip()
            if s[:1] in "{[":
                try:
                    data = json.loads(s)
                    break
                except Exception:
                    continue
    return ok, data, "\n".join(texts)


def _find_rows(data: Any, status_keys: tuple[str, ...]) -> list[dict] | None:
    """在任意嵌套结构里找第一组「带状态字段的对象列表」，兼容不同分页包装"""
    if isinstance(data, list):
        if data and all(isinstance(x, dict) for x in data) and any(k in data[0] for k in status_keys):
            return data
        if not data:
            return []
        for x in data:
            r = _find_rows(x, status_keys)
            if r is not None:
                return r
    elif isinstance(data, dict):
        for v in data.values():
            if isinstance(v, (list, dict)):
                r = _find_rows(v, status_keys)
                if r is not None:
                    return r
    return None


def _truthy(v: Any) -> bool:
    return v in (True, 1, "1", "true", "True")


class Adapter:
    platform = ""

    async def check(self, client: MCPClient, item: dict, bizdate: str) -> dict:
        raise NotImplementedError


class HeartAdapter(Adapter):
    """Heart MCP · list_instances {taskCode, bizdate}；只看调度实例（backfill=false），手动重跑另算"""
    platform = "heart"

    async def check(self, client, item, bizdate):
        code = (item.get("taskKey") or "").strip()
        if not code:
            return result("error", "未填写 Heart 任务编码")
        ok, data, text = await _call_json(client, item.get("toolName") or "list_instances",
                                          {"taskCode": code, "bizdate": bizdate, "limit": 50})
        if not ok:
            hint = "任务编码在多个项目中重名，请联系 Heart 管理员改名" if "CONFLICT" in text.upper() or "40901" in text else ""
            return result("error", (hint + "；" if hint else "") + text[:300])
        rows = _find_rows(data, ("status",))
        if rows is None:
            return result("error", "无法解析 Heart 返回：" + text[:200])
        cycle = item.get("cycleNo")
        if cycle is not None and str(cycle) != "":
            rows = [r for r in rows if str(r.get("cycleNo", 0)) == str(cycle)]
        rows = [r for r in rows if str(r.get("bizdate") or bizdate)[:10] == bizdate]
        sched = [r for r in rows if not _truthy(r.get("backfill"))]
        reruns = sorted([r for r in rows if _truthy(r.get("backfill"))],
                        key=lambda r: str(r.get("createdAt") or ""), reverse=True)
        accept_rerun = item.get("acceptRerun", True) is not False
        rerun_ok = next((r for r in reruns if r.get("status") == "SUCCESS"), None) if accept_rerun else None
        rerun_live = next((r for r in reruns if r.get("status") in ("WAITING", "READY", "RUNNING")), None) if accept_rerun else None

        if not sched:
            if rerun_ok:
                return result("ready", "调度实例未生成，手动运行实例已成功", rerun_ok.get("id"), "SUCCESS")
            return result("waiting", f"{bizdate} 的调度实例尚未生成")
        s = sched[0]
        st = s.get("status")
        if st == "SUCCESS":
            return result("ready", "", s.get("id"), st)
        if st in ("FAILED", "KILLED", "SKIPPED"):
            if rerun_ok and str(rerun_ok.get("createdAt") or "") >= str(s.get("createdAt") or ""):
                return result("ready", f"调度实例 {st}，重跑实例已成功", rerun_ok.get("id"), "SUCCESS")
            if rerun_live:
                return result("waiting", f"调度实例 {st}，重跑实例 {rerun_live.get('status')}", rerun_live.get("id"), rerun_live.get("status"))
            return result("failed", f"上游实例状态 {st}" + (f"：{s.get('errorSummary')}" if s.get("errorSummary") else ""), s.get("id"), st)
        return result("waiting", f"上游实例状态 {st}", s.get("id"), st)


class DataWorksAdapter(Adapter):
    """
    阿里云官方 DataWorks MCP Server。默认按 DataWorks OpenAPI 2024-05-18 的 ListInstances：
    ProjectId + TaskId + Bizdate（业务日期 00:00 的毫秒时间戳）。工具名 / 额外参数可在依赖项里覆盖：
    toolName、extraArgs、bizdateFormat（ms | yyyy-MM-dd | yyyyMMdd）。
    """
    platform = "dataworks"
    SUCCESS = {"success"}
    FAILED = {"failure", "failed", "error", "stopped", "killed"}

    async def check(self, client, item, bizdate):
        task_id = (str(item.get("taskKey") or "")).strip()
        if not task_id:
            return result("error", "未填写 DataWorks 节点/任务 ID")
        fmt = item.get("bizdateFormat") or "ms"
        d = datetime.strptime(bizdate, "%Y-%m-%d")
        if fmt == "ms":
            bd: Any = int(d.replace(tzinfo=ZoneInfo(item.get("timezone") or "Asia/Shanghai")).timestamp() * 1000)
        elif fmt == "yyyyMMdd":
            bd = d.strftime("%Y%m%d")
        else:
            bd = bizdate
        args: dict[str, Any] = {"TaskId": int(task_id) if task_id.isdigit() else task_id, "Bizdate": bd}
        if item.get("projectId"):
            p = str(item["projectId"])
            args["ProjectId"] = int(p) if p.isdigit() else p
        args.update(item.get("extraArgs") or {})
        ok, data, text = await _call_json(client, item.get("toolName") or "ListInstances", args)
        if not ok:
            return result("error", text[:300])
        rows = _find_rows(data, ("Status", "status"))
        if rows is None:
            return result("error", "无法解析 DataWorks 返回：" + text[:200])
        if not rows:
            return result("waiting", f"{bizdate} 的实例尚未生成")
        # 优先看周期调度实例；DataWorks 重跑复用同一实例，状态直接反映最新结果
        sched = [r for r in rows if "schedul" in str(r.get("RunType") or r.get("TriggerType") or "scheduler").lower()] or rows
        r = sched[0]
        st = str(r.get("Status") or r.get("status") or "")
        iid = r.get("Id") or r.get("InstanceId") or r.get("id")
        if st.lower() in self.SUCCESS:
            return result("ready", "", iid, st)
        if st.lower() in self.FAILED:
            return result("failed", f"上游实例状态 {st}", iid, st)
        return result("waiting", f"上游实例状态 {st}", iid, st)


ADAPTERS: dict[str, Adapter] = {a.platform: a for a in (HeartAdapter(), DataWorksAdapter())}


async def check_all(checks: list[dict]) -> list[dict]:
    """checks: [{key, plugin:{endpoint, transport, headers}, item:{platform, taskKey, ...}, bizdate}]；同一插件复用连接"""
    out: dict[str, dict] = {}
    groups: dict[str, list[dict]] = {}
    for c in checks:
        p = c.get("plugin") or {}
        groups.setdefault(json.dumps([p.get("endpoint"), p.get("transport"), p.get("headers")], sort_keys=True, default=str), []).append(c)
    for cs in groups.values():
        p = cs[0].get("plugin") or {}
        try:
            async with MCPClient(p["endpoint"], p.get("transport"), p.get("headers"), timeout=30) as client:
                for c in cs:
                    item = c.get("item") or {}
                    adapter = ADAPTERS.get((item.get("platform") or "").lower())
                    if adapter is None:
                        out[str(c.get("key"))] = result("error", f"不支持的平台 {item.get('platform')}")
                        continue
                    try:
                        out[str(c.get("key"))] = await adapter.check(client, item, c["bizdate"])
                    except Exception as e:
                        out[str(c.get("key"))] = result("error", f"{type(e).__name__}: {e}"[:300])
        except Exception as e:
            for c in cs:
                out[str(c.get("key"))] = result("error", f"连接 MCP 源失败：{e}"[:300])
    return [{"key": c.get("key"), **out[str(c.get("key"))]} for c in checks]
