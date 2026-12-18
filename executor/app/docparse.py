"""评测用例文档解析。

表格类（Excel / CSV / JSON / JSONL，以及 Word、Markdown 里的表格）返回各工作表的行，并按表头猜出
「问题 / 参考答案 / 评分要点」列；文本类（PDF / Word / TXT / Markdown）返回全文，并识别
「问：…答：…」「Q1: … A1: …」「【问题】…【答案】…」这类问答格式。

返回结构：
{
  "kind": "table" | "text",
  "sheets": [{"name", "header": [...], "rows": [[...]], "totalRows", "headerDetected", "mapping": {"input", "expected", "criteria"}}],
  "text": "...", "chars": 全文字数, "truncated": 是否截断, "pages": PDF 页数,
  "qa": [{"input", "expected", "source"}],
}
"""
from __future__ import annotations

import csv
import datetime as _dt
import io
import json
import re
import unicodedata
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

MAX_ROWS = 2000
MAX_COLS = 30
MAX_SHEETS = 20
MAX_CELL = 20000
TEXT_LIMIT = 200_000
MAX_PDF_PAGES = 500
MAX_QA = 500

TABLE_EXTS = {".xlsx", ".xlsm", ".xls", ".csv", ".tsv", ".json", ".jsonl"}
TEXT_EXTS = {".pdf", ".docx", ".txt", ".md", ".markdown"}


class DocError(Exception):
    """给用户看的解析错误"""


# ------------------------------------------------------------------ 入口

def extract(file_path: str, file_name: str = "") -> dict:
    p = Path(file_path)
    ext = Path(file_name).suffix.lower() if file_name else p.suffix.lower()
    if not ext:
        ext = p.suffix.lower()
    if ext in (".xlsx", ".xlsm"):
        return _table_result(_read_xlsx(p))
    if ext == ".xls":
        return _table_result(_read_xls(p))
    if ext in (".csv", ".tsv"):
        return _table_result([("Sheet1", _read_csv(p, ext))])
    if ext in (".json", ".jsonl"):
        return _table_result(_read_json(p, ext))
    if ext == ".pdf":
        text, pages = _read_pdf(p)
        return _text_result(text, [], pages)
    if ext == ".docx":
        text, tables = _read_docx(p)
        return _text_result(text, tables)
    if ext in (".txt", ".md", ".markdown"):
        text = _decode(p.read_bytes())
        return _text_result(text, _markdown_tables(text))
    raise DocError(f"不支持 {ext or '无扩展名'} 文件")


def _table_result(raw_sheets: list[tuple[str, list[list]]]) -> dict:
    sheets = [s for s in (_sheet(name, rows) for name, rows in raw_sheets[:MAX_SHEETS]) if s]
    if not sheets:
        raise DocError("表格里没有数据")
    return {"kind": "table", "sheets": sheets, "text": "", "chars": 0, "truncated": False, "qa": []}


def _text_result(text: str, tables: list[tuple[str, list[list]]], pages: int | None = None) -> dict:
    text = _clean_text(text)
    sheets = [s for s in (_sheet(name, rows) for name, rows in tables[:MAX_SHEETS]) if s]
    qa = find_qa(text)
    if not text.strip() and not sheets:
        raise DocError("文档里没有可提取的文字")
    # 文档里有带表头的表格而正文没有问答时，按表格处理更合适
    kind = "table" if sheets and not qa and any(s["headerDetected"] for s in sheets) else "text"
    out = {
        "kind": kind, "sheets": sheets, "text": text[:TEXT_LIMIT], "chars": len(text),
        "truncated": len(text) > TEXT_LIMIT, "qa": qa,
    }
    if pages is not None:
        out["pages"] = pages
    return out


# ------------------------------------------------------------------ 表格

def _cell(v) -> str:
    if v is None:
        return ""
    if isinstance(v, bool):
        return "是" if v else "否"
    if isinstance(v, float) and v.is_integer():
        return str(int(v))
    if isinstance(v, (_dt.datetime, _dt.date)):
        return v.isoformat(sep=" ") if isinstance(v, _dt.datetime) else v.isoformat()
    if isinstance(v, (dict, list)):
        v = json.dumps(v, ensure_ascii=False)
    s = str(v).replace("\r\n", "\n").replace("\r", "\n").strip()
    return s[:MAX_CELL]


def _read_xlsx(p: Path) -> list[tuple[str, list[list]]]:
    import openpyxl
    try:
        wb = openpyxl.load_workbook(p, read_only=True, data_only=True)
    except Exception as e:  # noqa: BLE001
        raise DocError(f"Excel 文件打不开：{e}") from e
    out = []
    for ws in wb.worksheets[:MAX_SHEETS]:
        rows = []
        for r in ws.iter_rows(values_only=True):
            rows.append(list(r)[:MAX_COLS * 2])
            if len(rows) > MAX_ROWS + 1:
                break
        out.append((ws.title, rows))
    wb.close()
    return out


def _read_xls(p: Path) -> list[tuple[str, list[list]]]:
    import xlrd
    try:
        wb = xlrd.open_workbook(str(p))
    except Exception as e:  # noqa: BLE001
        raise DocError(f"Excel 文件打不开：{e}") from e
    return [(sh.name, [sh.row_values(i)[:MAX_COLS * 2] for i in range(min(sh.nrows, MAX_ROWS + 1))]) for sh in wb.sheets()[:MAX_SHEETS]]


def _decode(raw: bytes) -> str:
    for enc in ("utf-8-sig", "gb18030"):
        try:
            return raw.decode(enc)
        except UnicodeDecodeError:
            continue
    return raw.decode("latin-1")


def _read_csv(p: Path, ext: str) -> list[list]:
    text = _decode(p.read_bytes())
    if ext == ".tsv":
        delim = "\t"
    else:
        try:
            delim = csv.Sniffer().sniff(text[:20000], delimiters=",;\t|").delimiter
        except csv.Error:
            delim = ","
    rows = []
    for r in csv.reader(io.StringIO(text), delimiter=delim):
        rows.append(r[:MAX_COLS * 2])
        if len(rows) > MAX_ROWS + 1:
            break
    return rows


def _read_json(p: Path, ext: str) -> list[tuple[str, list[list]]]:
    text = _decode(p.read_bytes())
    try:
        if ext == ".jsonl":
            data = [json.loads(line) for line in text.splitlines() if line.strip()]
        else:
            data = json.loads(text)
    except json.JSONDecodeError as e:
        raise DocError(f"JSON 格式不对：第 {e.lineno} 行 {e.msg}") from e
    if isinstance(data, dict):
        lists = [v for v in data.values() if isinstance(v, list) and v]
        if not lists:
            raise DocError("JSON 里没有找到用例列表（应为数组，或对象里包含数组）")
        data = lists[0]
    if not isinstance(data, list) or not data:
        raise DocError("JSON 里没有找到用例列表")
    if all(isinstance(x, dict) for x in data):
        keys: list[str] = []
        for d in data[:MAX_ROWS]:
            for k in d:
                if k not in keys and len(keys) < MAX_COLS:
                    keys.append(k)
        rows = [keys] + [[d.get(k) for k in keys] for d in data[:MAX_ROWS]]
    elif all(isinstance(x, list) for x in data):
        rows = data[:MAX_ROWS + 1]
    else:
        rows = [["问题"]] + [[x] for x in data[:MAX_ROWS]]
    return [("JSON", rows)]


_KEYS = {
    "input": ["问题", "题目", "用户输入", "输入", "提问", "问句", "测试问题", "用例", "指令", "query", "question", "prompt",
              "input", "instruction", "user", "q"],
    "expected": ["参考答案", "标准答案", "期望输出", "期望结果", "预期结果", "预期输出", "期望答案", "预期", "期望", "答案", "回答",
                 "answer", "expected", "reference", "output", "groundtruth", "gt", "a"],
    "criteria": ["评分要点", "评分标准", "评测标准", "评估标准", "得分点", "要点", "检查点", "criteria", "rubric", "scoring"],
}


def _norm(h: str) -> str:
    return re.sub(r"[\s_\-:：*（）()【】\[\]]", "", h).lower()


def _score(header: str, key: str) -> int:
    h = _norm(header)
    if not h:
        return 0
    if h == key:
        return 3
    # 英文短词（q / a / gt）只认整列名，避免 length 里的 gt 这类误配
    if key.isascii() and len(key) < 4:
        return 0
    if h.startswith(key) or h.endswith(key):
        return 2
    if not key.isascii() and key in h:
        return 1
    return 0


def _guess_mapping(header: list[str]) -> tuple[bool, dict]:
    best: dict[str, tuple[int, int]] = {}
    for cat, keys in _KEYS.items():
        for i, h in enumerate(header):
            sc = max(_score(h, k) for k in keys)
            if sc and (cat not in best or sc > best[cat][0]):
                best[cat] = (sc, i)
    mapping: dict = {"input": None, "expected": None, "criteria": None}
    used: set[int] = set()
    for cat in ("input", "expected", "criteria"):
        if cat in best and best[cat][1] not in used:
            mapping[cat] = best[cat][1]
            used.add(best[cat][1])
    detected = mapping["input"] is not None or mapping["expected"] is not None
    if mapping["input"] is None:
        free = [i for i in range(len(header)) if i not in used]
        mapping["input"] = free[0] if free else 0
    return detected, mapping


def _sheet(name: str, rows: list[list]) -> dict | None:
    rows = [[_cell(c) for c in r] for r in rows]
    rows = [r for r in rows if any(c for c in r)]
    if not rows:
        return None
    width = max(len(r) for r in rows)
    while width > 0 and not any(len(r) >= width and r[width - 1] for r in rows):
        width -= 1
    width = min(width, MAX_COLS)
    rows = [(r + [""] * width)[:width] for r in rows]
    detected, mapping = _guess_mapping(rows[0])
    if detected:
        header, data = [h or f"列{i + 1}" for i, h in enumerate(rows[0])], rows[1:]
    else:
        header, data = [f"列{i + 1}" for i in range(width)], rows
        mapping = {"input": 0, "expected": 1 if width > 1 else None, "criteria": None}
    if not data:
        return None
    return {
        "name": str(name)[:60], "header": header, "rows": data[:MAX_ROWS], "totalRows": len(data),
        "headerDetected": detected, "mapping": mapping,
    }


def _markdown_tables(text: str) -> list[tuple[str, list[list]]]:
    out, cur = [], []
    sep = re.compile(r"^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)*\|?\s*$")
    for line in text.splitlines() + [""]:
        if line.strip().startswith("|") and line.strip().endswith("|"):
            if not sep.match(line):
                cur.append([c.strip().replace("<br>", "\n") for c in line.strip().strip("|").split("|")])
            continue
        if len(cur) >= 2:
            out.append((f"表格{len(out) + 1}", cur))
        cur = []
    return out


# ------------------------------------------------------------------ 文本

# PDF 里常见用「康熙部首 / 部首补充」字符画汉字（如 ⾏ ⼯ ⻝ ⻓），看着一样但码位不同，搜索和模型阅读都会受影响。
# 康熙部首区和兼容汉字区按 NFKC 换回统一汉字；部首补充区 NFKC 不处理，用常见的对照表（来自 Unicode EquivalentUnifiedIdeograph）。
# 只替换这几个区的字符，不对全文做 NFKC，避免把中文全角标点改成半角。
_RADICAL_SUPPLEMENT = {
    "⺠": "民", "⻄": "西", "⻅": "见", "⻆": "角", "⻉": "贝", "⻋": "车", "⻑": "長", "⻓": "长", "⻔": "门",
    "⻗": "雨", "⻘": "青", "⻙": "韦", "⻚": "页", "⻛": "风", "⻜": "飞", "⻝": "食", "⻢": "马", "⻣": "骨",
    "⻤": "鬼", "⻥": "鱼", "⻦": "鸟", "⻧": "卤", "⻨": "麦", "⻩": "黄", "⻬": "齐", "⻮": "齿", "⻰": "龙",
}


def _build_cjk_table() -> dict[int, str]:
    table: dict[int, str] = {}
    for lo, hi in ((0x2E80, 0x2EFF), (0x2F00, 0x2FDF), (0xF900, 0xFAFF)):
        for o in range(lo, hi + 1):
            ch = chr(o)
            t = _RADICAL_SUPPLEMENT.get(ch) or unicodedata.normalize("NFKC", ch)
            if t != ch and len(t) == 1:
                table[o] = t
    return table


_CJK_TABLE = _build_cjk_table()


def fix_cjk(text: str) -> str:
    return text.translate(_CJK_TABLE)


def _read_pdf(p: Path) -> tuple[str, int]:
    try:
        from pypdf import PdfReader
    except ImportError as e:  # 镜像还没装 pypdf
        raise DocError("执行器缺少 PDF 解析组件（pypdf），请重新构建 executor 镜像") from e
    try:
        reader = PdfReader(str(p))
        if reader.is_encrypted:
            try:
                ok = reader.decrypt("")
            except Exception:  # noqa: BLE001
                ok = 0
            if not ok:
                raise DocError("PDF 设置了密码，请先去掉密码再上传")
        pages = reader.pages
        n = len(pages)
        parts = []
        for i in range(min(n, MAX_PDF_PAGES)):
            try:
                parts.append(pages[i].extract_text() or "")
            except Exception:  # noqa: BLE001  单页解析失败不影响其他页
                parts.append("")
    except DocError:
        raise
    except Exception as e:  # noqa: BLE001
        raise DocError(f"PDF 文件打不开，可能已损坏或不是标准 PDF（{e}）") from e
    text = fix_cjk("\n\n".join(parts))
    if len(re.sub(r"\s", "", text)) < 10:
        raise DocError("这个 PDF 里没有可提取的文字（可能是扫描件或图片），请先转成文字版 PDF 或 Word 再上传")
    return text, n


_W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"


def _para_text(p) -> str:
    out = []
    for el in p.iter():
        if el.tag == _W + "t" and el.text:
            out.append(el.text)
        elif el.tag == _W + "tab":
            out.append("\t")
        elif el.tag in (_W + "br", _W + "cr"):
            out.append("\n")
    return "".join(out)


def _read_docx(p: Path) -> tuple[str, list[tuple[str, list[list]]]]:
    try:
        with zipfile.ZipFile(p) as z:
            xml = z.read("word/document.xml")
    except (zipfile.BadZipFile, KeyError) as e:
        raise DocError("Word 文件打不开（不是有效的 .docx）") from e
    root = ET.fromstring(xml)
    body = root.find(_W + "body")
    if body is None:
        return "", []
    lines: list[str] = []
    tables: list[tuple[str, list[list]]] = []
    for el in body:
        if el.tag == _W + "p":
            lines.append(_para_text(el))
        elif el.tag == _W + "tbl":
            rows = []
            for tr in el.iter(_W + "tr"):
                cells = []
                for tc in tr.findall(_W + "tc"):
                    cells.append("\n".join(_para_text(x) for x in tc.findall(_W + "p")).strip())
                rows.append(cells)
            if rows:
                tables.append((f"表格{len(tables) + 1}", rows))
                lines.append("")
                lines.append(f"【表格{len(tables)}】")
                lines.extend("\t".join(c.replace("\n", " ") for c in r) for r in rows)
                lines.append("")
    return "\n".join(lines), tables


def _clean_text(text: str) -> str:
    text = text.replace("\r\n", "\n").replace("\r", "\n").replace("　", " ").replace("\x00", "")
    text = re.sub(r"[ \t]+\n", "\n", text)
    return re.sub(r"\n{3,}", "\n\n", text).strip()


_Q_WORDS = r"(?:Q|问题|问|题目|提问|Question)"
_A_WORDS = r"(?:A|答案|参考答案|标准答案|答|回答|Answer)"
_PREFIX = r"^\s*(?:[-*•>]\s*|\d{1,3}\s*[.、)）]\s*)?"


def _marker(words: str) -> re.Pattern:
    # 「Q1. / 问题3、」需要编号；不带编号时只认冒号，或【问题】这种括号写法，避免把「问题、风险」这类正文当成问题
    return re.compile(
        _PREFIX + r"(?:" + words + r"\s*\d{1,4}\s*[:：.、)）]"
        + r"|" + words + r"\s*[:：]"
        + r"|[【\[]\s*" + words + r"\s*\d{0,4}\s*[】\]]\s*[:：]?)\s*(.*)$",
        re.I,
    )


Q_RE = _marker(_Q_WORDS)
A_RE = _marker(_A_WORDS)
# 表格（Word 表格在正文里的分隔行、Markdown 表格行）不是问题或答案的续行
TABLE_LINE_RE = re.compile(r"^\s*(?:【表格\d+】\s*$|\|.*\|)")


def find_qa(text: str) -> list[dict]:
    pairs: list[dict] = []
    q: list[str] | None = None
    a: list[str] | None = None
    mode = None

    def flush():
        if q is None:
            return
        qs = "\n".join(q).strip()
        if qs and len(pairs) < MAX_QA:
            pairs.append({"input": qs, "expected": "\n".join(a or []).strip(), "source": f"第 {len(pairs) + 1} 组问答"})

    for raw in text.splitlines():
        line = re.sub(r"\*\*|__", "", raw)
        mq = Q_RE.match(line)
        ma = None if mq else A_RE.match(line)
        if mq:
            flush()
            q, a, mode = [mq.group(1)], None, "q"
        elif TABLE_LINE_RE.match(line):
            mode = None
        elif ma and q is not None:
            a, mode = [ma.group(1)], "a"
        elif mode == "q" and q is not None:
            q.append(raw)
        elif mode == "a" and a is not None:
            a.append(raw)
    flush()
    # 只有一组且没有答案时多半是误判（例如正文里偶然出现的「问：」），不算识别到问答
    if len(pairs) == 1 and not pairs[0]["expected"]:
        return []
    return pairs
