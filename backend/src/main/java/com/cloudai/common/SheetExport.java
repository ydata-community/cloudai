package com.cloudai.common;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 表格导出：同一份表头 + 行数据，输出 Excel（.xlsx）或 CSV。
 * <ul>
 *   <li>xlsx 是手写的最小 SpreadsheetML（不引入 POI）：首行冻结、自动筛选、列宽按内容估算、长文本换行、行高按内容估算（最多 8 行）。
 *   字符串用 inlineStr 写入，Excel 不会把以 = 开头的内容当公式执行。</li>
 *   <li>CSV 只导出第一个工作表，带 BOM（Excel 直接打开不乱码），= + - @ 开头的内容前加 ' 防止被当成公式。</li>
 * </ul>
 */
public final class SheetExport {
    private SheetExport() {}

    /** Excel 单元格最多 32767 个字符 */
    private static final int CELL_LIMIT = 32_000;
    private static final int MAX_WIDTH = 60, MIN_WIDTH = 8, MAX_LINES = 8;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public static final class Sheet {
        private final String name;
        private final List<String> headers;
        private final List<List<Object>> rows = new ArrayList<>();
        private int[] widths;
        private boolean table = true;

        public Sheet(String name, List<String> headers) {
            this.name = name;
            this.headers = headers;
        }

        public Sheet add(List<Object> row) {
            rows.add(row);
            return this;
        }

        /** 指定列宽（字符数，中文算 2），不指定的列按内容估算 */
        public Sheet widths(int... w) {
            this.widths = w;
            return this;
        }

        /** 键值对式的说明表：不冻结首行、不加筛选 */
        public Sheet plain() {
            this.table = false;
            return this;
        }

        public int size() {
            return rows.size();
        }
    }

    public static ResponseEntity<byte[]> download(String baseName, String format, List<Sheet> sheets) {
        boolean csv = "csv".equalsIgnoreCase(format);
        byte[] body = csv ? csv(sheets.get(0)) : xlsx(sheets);
        String fn = URLEncoder.encode(fileName(baseName) + (csv ? ".csv" : ".xlsx"), StandardCharsets.UTF_8).replace("+", "%20");
        MediaType type = csv ? new MediaType("text", "csv", StandardCharsets.UTF_8)
                : MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + fn)
                .contentType(type)
                .body(body);
    }

    /** 文件名里去掉系统不允许的字符 */
    public static String fileName(String s) {
        String n = s == null ? "" : s.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]+", "_").trim();
        if (n.isEmpty()) n = "export";
        return n.length() > 100 ? n.substring(0, 100) : n;
    }

    // ------------------------------------------------------------------ CSV

    public static byte[] csv(Sheet s) {
        StringBuilder sb = new StringBuilder("\uFEFF");
        csvLine(sb, new ArrayList<>(s.headers));
        for (List<Object> r : s.rows) csvLine(sb, r);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void csvLine(StringBuilder sb, List<?> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) sb.append(',');
            Object v = cells.get(i);
            String s = text(v);
            if (!(v instanceof Number) && !s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0) s = "'" + s;
            sb.append('"').append(s.replace("\"", "\"\"")).append('"');
        }
        sb.append("\r\n");
    }

    // ------------------------------------------------------------------ xlsx

    public static byte[] xlsx(List<Sheet> sheets) {
        List<String> names = sheetNames(sheets);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
            put(zip, "[Content_Types].xml", contentTypes(sheets.size()));
            put(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">\
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>\
                    </Relationships>""");
            put(zip, "xl/workbook.xml", workbook(sheets, names));
            put(zip, "xl/_rels/workbook.xml.rels", workbookRels(sheets.size()));
            put(zip, "xl/styles.xml", STYLES);
            for (int i = 0; i < sheets.size(); i++) put(zip, "xl/worksheets/sheet" + (i + 1) + ".xml", sheet(sheets.get(i), i == 0));
            zip.finish();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bos.toByteArray();
    }

    private static void put(ZipOutputStream zip, String path, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String contentTypes(int n) {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">\
                <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>\
                <Default Extension="xml" ContentType="application/xml"/>\
                <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>\
                <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""");
        for (int i = 1; i <= n; i++) {
            sb.append("<Override PartName=\"/xl/worksheets/sheet").append(i)
                    .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        return sb.append("</Types>").toString();
    }

    private static String workbook(List<Sheet> sheets, List<String> names) {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" \
                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">\
                <bookViews><workbookView/></bookViews><sheets>""");
        for (int i = 0; i < names.size(); i++) {
            sb.append("<sheet name=\"").append(esc(names.get(i))).append("\" sheetId=\"").append(i + 1).append("\" r:id=\"rId").append(i + 1).append("\"/>");
        }
        sb.append("</sheets>");
        StringBuilder defs = new StringBuilder();
        for (int i = 0; i < sheets.size(); i++) {
            Sheet s = sheets.get(i);
            if (!s.table || s.headers.isEmpty()) continue;
            String ref = "'" + names.get(i).replace("'", "''") + "'!$A$1:$" + col(s.headers.size() - 1) + "$" + (s.rows.size() + 1);
            defs.append("<definedName name=\"_xlnm._FilterDatabase\" localSheetId=\"").append(i).append("\" hidden=\"1\">")
                    .append(esc(ref)).append("</definedName>");
        }
        if (!defs.isEmpty()) sb.append("<definedNames>").append(defs).append("</definedNames>");
        return sb.append("</workbook>").toString();
    }

    private static String workbookRels(int n) {
        StringBuilder sb = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""");
        for (int i = 1; i <= n; i++) {
            sb.append("<Relationship Id=\"rId").append(i)
                    .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
                    .append(i).append(".xml\"/>");
        }
        sb.append("<Relationship Id=\"rId").append(n + 1)
                .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>");
        return sb.append("</Relationships>").toString();
    }

    /** 样式：0 默认；1 表头（加粗、浅色底、下边框）；2 文本（顶端对齐、换行）；3 数字（顶端对齐） */
    private static final String STYLES = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">\
            <fonts count="2">\
            <font><sz val="11"/><name val="等线"/><family val="2"/><charset val="134"/></font>\
            <font><b/><sz val="11"/><name val="等线"/><family val="2"/><charset val="134"/></font>\
            </fonts>\
            <fills count="3">\
            <fill><patternFill patternType="none"/></fill>\
            <fill><patternFill patternType="gray125"/></fill>\
            <fill><patternFill patternType="solid"><fgColor rgb="FFD3DEEF"/><bgColor indexed="64"/></patternFill></fill>\
            </fills>\
            <borders count="2">\
            <border><left/><right/><top/><bottom/><diagonal/></border>\
            <border><left/><right/><top/><bottom style="thin"><color rgb="FF3A5A98"/></bottom><diagonal/></border>\
            </borders>\
            <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>\
            <cellXfs count="4">\
            <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>\
            <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1">\
            <alignment vertical="center" wrapText="1"/></xf>\
            <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf>\
            <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top"/></xf>\
            </cellXfs>\
            <cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>\
            </styleSheet>""";

    private static String sheet(Sheet s, boolean first) {
        int cols = s.headers.size();
        int[] w = new int[cols];
        for (int c = 0; c < cols; c++) {
            if (s.widths != null && c < s.widths.length && s.widths[c] > 0) {
                w[c] = s.widths[c];
                continue;
            }
            int max = width(s.headers.get(c)) + 2;
            int n = 0;
            for (List<Object> r : s.rows) {
                if (++n > 300) break;
                if (c < r.size()) max = Math.max(max, firstLineWidth(text(r.get(c))) + 2);
            }
            w[c] = Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, max));
        }
        String last = col(Math.max(cols, 1) - 1) + (s.rows.size() + 1);
        StringBuilder sb = new StringBuilder(64 * 1024);
        sb.append("""
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" \
                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""");
        sb.append("<dimension ref=\"A1:").append(last).append("\"/>");
        sb.append("<sheetViews><sheetView workbookViewId=\"0\"").append(first ? " tabSelected=\"1\"" : "").append(">");
        if (s.table) {
            sb.append("<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>")
                    .append("<selection pane=\"bottomLeft\" activeCell=\"A2\" sqref=\"A2\"/>");
        }
        sb.append("</sheetView></sheetViews><sheetFormatPr defaultRowHeight=\"16\"/>");
        if (cols > 0) {
            sb.append("<cols>");
            for (int c = 0; c < cols; c++) {
                sb.append("<col min=\"").append(c + 1).append("\" max=\"").append(c + 1).append("\" width=\"").append(w[c] + 0.7).append("\" customWidth=\"1\"/>");
            }
            sb.append("</cols>");
        }
        sb.append("<sheetData>");
        sb.append("<row r=\"1\" ht=\"22\" customHeight=\"1\">");
        for (int c = 0; c < cols; c++) cell(sb, c, 1, s.headers.get(c), 1);
        sb.append("</row>");
        int r = 1;
        for (List<Object> row : s.rows) {
            r++;
            int lines = 1;
            for (int c = 0; c < Math.min(cols, row.size()); c++) {
                Object v = row.get(c);
                if (v == null || v instanceof Number) continue;
                lines = Math.max(lines, lines(text(v), w[c]));
            }
            sb.append("<row r=\"").append(r).append("\"");
            if (lines > 1) sb.append(" ht=\"").append(Math.min(lines, MAX_LINES) * 15 + 3).append("\" customHeight=\"1\"");
            sb.append(">");
            for (int c = 0; c < Math.min(cols, row.size()); c++) cell(sb, c, r, row.get(c), -1);
            sb.append("</row>");
        }
        sb.append("</sheetData>");
        if (s.table && cols > 0) sb.append("<autoFilter ref=\"A1:").append(last).append("\"/>");
        sb.append("<pageMargins left=\"0.7\" right=\"0.7\" top=\"0.75\" bottom=\"0.75\" header=\"0.3\" footer=\"0.3\"/>");
        return sb.append("</worksheet>").toString();
    }

    private static void cell(StringBuilder sb, int c, int r, Object v, int style) {
        if (v == null) return;
        String ref = col(c) + r;
        if (v instanceof Number n && !(v instanceof Double d && (d.isNaN() || d.isInfinite()))) {
            sb.append("<c r=\"").append(ref).append("\" s=\"").append(style < 0 ? 3 : style).append("\"><v>").append(num(n)).append("</v></c>");
            return;
        }
        String t = clean(text(v));
        if (t.isEmpty()) return;
        sb.append("<c r=\"").append(ref).append("\" s=\"").append(style < 0 ? 2 : style).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                .append(esc(t)).append("</t></is></c>");
    }

    private static String num(Number n) {
        if (n instanceof BigDecimal b) return b.stripTrailingZeros().toPlainString();
        if (n instanceof Double || n instanceof Float) {
            double d = n.doubleValue();
            return d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf((long) d) : String.valueOf(d);
        }
        return n.toString();
    }

    // ------------------------------------------------------------------ 工具

    public static String text(Object v) {
        if (v == null) return "";
        if (v instanceof LocalDateTime t) return t.format(TIME);
        if (v instanceof Boolean b) return b ? "是" : "否";
        if (v instanceof BigDecimal b) return b.stripTrailingZeros().toPlainString();
        if (v instanceof JsonNode n) return n.isMissingNode() || n.isNull() ? "" : n.isValueNode() ? n.asText() : n.toString();
        return String.valueOf(v);
    }

    /** 去掉 XML 不允许的控制字符和落单的代理字符，超长截断 */
    private static String clean(String s) {
        if (s.indexOf('\r') >= 0) s = s.replace("\r\n", "\n").replace('\r', '\n');
        if (s.length() > CELL_LIMIT) {
            int cut = CELL_LIMIT;
            if (Character.isHighSurrogate(s.charAt(cut - 1))) cut--;
            s = s.substring(0, cut) + "…（超出 Excel 单元格长度，已截断）";
        }
        StringBuilder sb = null;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean ok;
            if (Character.isHighSurrogate(ch)) {
                ok = i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1));
                if (ok) {
                    if (sb != null) sb.append(ch).append(s.charAt(i + 1));
                    i++;
                    continue;
                }
            } else if (Character.isLowSurrogate(ch)) {
                ok = false;
            } else {
                ok = ch == '\t' || ch == '\n' || ch == '\r' || (ch >= 0x20 && ch != 0xFFFE && ch != 0xFFFF);
            }
            if (!ok && sb == null) sb = new StringBuilder(s.length()).append(s, 0, i);
            if (ok && sb != null) sb.append(ch);
        }
        return sb == null ? s : sb.toString();
    }

    private static String esc(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                default -> sb.append(ch);
            }
        }
        return sb.toString();
    }

    /** 0 → A，25 → Z，26 → AA */
    static String col(int i) {
        StringBuilder sb = new StringBuilder();
        for (int n = i + 1; n > 0; n = (n - 1) / 26) sb.insert(0, (char) ('A' + (n - 1) % 26));
        return sb.toString();
    }

    /** 显示宽度：中文、全角字符算 2 */
    private static int width(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            w += cp >= 0x2E80 ? 2 : 1;
            i += Character.charCount(cp);
        }
        return w;
    }

    private static int firstLineWidth(String s) {
        int nl = s.indexOf('\n');
        return width(nl < 0 ? s : s.substring(0, nl));
    }

    /** 按列宽估算换行后的行数 */
    private static int lines(String s, int colWidth) {
        if (s.isEmpty()) return 1;
        int per = Math.max(4, colWidth - 1), n = 0;
        for (String line : s.split("\n", -1)) {
            n += Math.max(1, (width(line) + per - 1) / per);
            if (n > MAX_LINES) return MAX_LINES;
        }
        return n;
    }

    /** 工作表名：最多 31 个字符，不能有 []:*?/\，不能重名 */
    private static List<String> sheetNames(List<Sheet> sheets) {
        Set<String> used = new HashSet<>();
        List<String> out = new ArrayList<>();
        for (int i = 0; i < sheets.size(); i++) {
            String n = sheets.get(i).name == null ? "" : sheets.get(i).name.replaceAll("[\\[\\]:*?/\\\\]", " ").trim();
            n = n.replaceAll("^'+|'+$", "");
            if (n.isEmpty()) n = "Sheet" + (i + 1);
            if (n.length() > 31) n = n.substring(0, 31);
            String base = n;
            for (int k = 2; !used.add(n.toLowerCase()); k++) {
                String suffix = "(" + k + ")";
                n = (base.length() + suffix.length() > 31 ? base.substring(0, 31 - suffix.length()) : base) + suffix;
            }
            out.add(n);
        }
        return out;
    }

    /** 方便拼行：SheetExport.row(a, b, c) */
    public static List<Object> row(Object... cells) {
        return new ArrayList<>(Arrays.asList(cells));
    }
}
