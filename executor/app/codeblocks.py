"""
代码块：用户在 Agent「编排配置 → 代码块」里编写的 Python 脚本。

执行前落盘到会话工作区 .codeblocks/<name>.py，并各自注册为一个工具 code_<name>。
脚本在沙箱工作目录里以独立子进程运行，环境变量与 Bash 工具一致（不继承执行器自身的密钥）。

脚本约定（两种写法都支持）：
1) 定义 main(params)：params 是调用时传入的 JSON 对象，返回值（dict / list / str / 数字）即工具结果；
2) 普通脚本：整段代码直接执行，参数通过全局变量 INPUT（dict）读取，print 的内容即工具结果。
   带 `if __name__ == "__main__":` 的脚本按普通脚本执行，不会再额外调用 main。
"""
from __future__ import annotations

import asyncio
import json
import os
import re
import shutil
import signal
import sys
import time
import uuid
from pathlib import Path
from typing import Any

from . import config
from .tools_builtin import Sandbox, _limit, _read_tail, safe_env

DIR = ".codeblocks"
NAME_RE = re.compile(r"^[a-zA-Z_][a-zA-Z0-9_]{0,39}$")

RUNNER = r'''
import inspect, json, re, runpy, sys, traceback


def _load():
    raw = sys.stdin.read()
    if not raw.strip():
        return {}
    try:
        v = json.loads(raw)
    except Exception:
        return {"input": raw}
    return v if isinstance(v, dict) else {"input": v}


def _run(path):
    params = _load()
    with open(path, encoding="utf-8") as f:
        src = f.read()
    guarded = re.search(r"^\s*if\s+__name__\s*==\s*[\"']__main__[\"']", src, re.M) is not None
    sys.argv = [path]
    ns = runpy.run_path(path, init_globals={"INPUT": params}, run_name="__main__" if guarded else "__codeblock__")
    fn = ns.get("main")
    if guarded or not callable(fn):
        return
    try:
        takes = len(inspect.signature(fn).parameters) > 0
    except (TypeError, ValueError):
        takes = True
    out = fn(params) if takes else fn()
    if out is not None:
        print(out if isinstance(out, str) else json.dumps(out, ensure_ascii=False, default=str))


if __name__ == "__main__":
    _path = sys.argv[1]
    try:
        _run(_path)
    except SystemExit:
        raise
    except BaseException:
        et, ev, tb = sys.exc_info()
        frames = [f for f in traceback.extract_tb(tb) if f.filename == _path]
        sys.stdout.flush()
        sys.stderr.write("Traceback (most recent call last):\n" + "".join(traceback.format_list(frames))
                         + "".join(traceback.format_exception_only(et, ev)))
        sys.exit(1)
'''.lstrip()


def install(root: Path, blocks: list[dict]) -> list[dict]:
    """把代码块写入工作区，返回成功落盘的代码块"""
    d = root / DIR
    d.mkdir(parents=True, exist_ok=True)
    (d / "_runner.py").write_text(RUNNER, "utf-8")
    ok = []
    for b in blocks:
        name = b.get("name") or ""
        if not NAME_RE.match(name) or not (b.get("code") or "").strip():
            continue
        (d / f"{name}.py").write_text(b["code"], "utf-8")
        ok.append(b)
    return ok


async def _exec(script: Path, cwd: Path, env: dict, params: Any, timeout: int, procs: set | None = None) -> dict:
    """运行一个代码块脚本；stdout / stderr 落临时文件，超时后仍能拿到已输出的内容"""
    runner = script.parent / "_runner.py"
    tag = f"{os.getpid()}-{uuid.uuid4().hex[:8]}"
    in_path, out_path, err_path = (script.parent / f".{tag}.{ext}" for ext in ("in", "out", "err"))
    in_path.write_text(json.dumps(params if params is not None else {}, ensure_ascii=False), "utf-8")
    env = dict(env)
    env.update({"PYTHONIOENCODING": "utf-8", "PYTHONDONTWRITEBYTECODE": "1"})
    t0 = time.time()
    timed_out = False
    code: int | None = None
    with open(in_path, "rb") as fin, open(out_path, "wb") as fout, open(err_path, "wb") as ferr:
        proc = await asyncio.create_subprocess_exec(
            sys.executable, "-u", str(runner), str(script), cwd=str(cwd), env=env,
            stdin=fin, stdout=fout, stderr=ferr, start_new_session=True,
        )
        if procs is not None:
            procs.add(proc)
        try:
            await asyncio.wait_for(proc.wait(), timeout=timeout)
            code = proc.returncode
        except asyncio.TimeoutError:
            timed_out = True
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except Exception:
                proc.kill()
            await proc.wait()
        except asyncio.CancelledError:
            try:
                os.killpg(proc.pid, signal.SIGKILL)
            except Exception:
                pass
            raise
        finally:
            if procs is not None:
                procs.discard(proc)
    try:
        return {
            "ok": code == 0 and not timed_out,
            "exit_code": code,
            "timed_out": timed_out,
            "timeout": timeout,
            "stdout": _read_tail(out_path, 1_000_000),
            "stderr": _read_tail(err_path, 200_000),
            "duration_ms": int((time.time() - t0) * 1000),
        }
    finally:
        for p in (in_path, out_path, err_path):
            try:
                p.unlink()
            except OSError:
                pass


def _format(r: dict) -> str:
    parts = []
    if r["stdout"].strip():
        parts.append(r["stdout"].rstrip())
    if r["stderr"].strip():
        parts.append("[stderr]\n" + r["stderr"].rstrip())
    if r["timed_out"]:
        parts.append(f"代码块执行超时（{r['timeout']}s），已终止")
    elif r["exit_code"]:
        parts.append(f"[exit code {r['exit_code']}]")
    return _limit("\n".join(parts) or "（代码块执行完成，无输出）")


async def run_tool(sb: Sandbox, block: dict, params: Any) -> tuple[bool, str]:
    """Agent 调用代码块工具"""
    script = sb.root / DIR / f"{block['name']}.py"
    if not script.is_file():
        install(sb.root, [block])
    timeout = max(5, min(int(block.get("timeout") or 60), config.BASH_TIMEOUT))
    r = await _exec(script, sb.root, safe_env(sb.env, sb.root), params, timeout, sb.procs)
    return r["ok"], _format(r)


async def run_once(code: str, params: Any, timeout: int = 30) -> dict:
    """编排配置里的「试运行」：在一次性临时目录中执行，结束后清理"""
    root = config.DATA_DIR / "tmp" / "codeblocks" / uuid.uuid4().hex
    try:
        (root / DIR).mkdir(parents=True, exist_ok=True)
        (root / DIR / "_runner.py").write_text(RUNNER, "utf-8")
        script = root / DIR / "main.py"
        script.write_text(code or "", "utf-8")
        r = await _exec(script, root, safe_env({}, root), params, max(1, min(int(timeout or 30), 120)))
        r["stdout"] = _limit(r["stdout"], 60_000)
        r["stderr"] = _limit(r["stderr"].replace(str(script), "main.py"), 20_000)
        return r
    finally:
        shutil.rmtree(root, ignore_errors=True)
