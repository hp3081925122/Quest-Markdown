package com.quest_markdown.client.markdown;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 解析任务文本中的所有 $...$ / $$...$$ 公式范围，以及单条 LaTeX 公式内可填参二次编辑的结构块（分数、上下标、根号、求和、积分、矩阵、方程组）
public final class FormulaStructureParser {
    private static final Pattern MATRIX_BEGIN_PATTERN = Pattern.compile("^\\\\begin\\{(bmatrix|pmatrix|vmatrix|Bmatrix|Vmatrix|matrix)\\}");

    private FormulaStructureParser() {
    }

    // 文本中出现的一条完整公式（含外层 $ 或 $$ 的字符起止区间）
    public record FormulaOccurrence(
            int index,
            int start,
            int end,
            String latex,
            boolean blockMode
    ) {
        public String shortLabel() {
            String compact = latex.replaceAll("\\s+", " ").trim();
            if (compact.length() > 14) {
                compact = compact.substring(0, 13) + "…";
            }
            return (blockMode ? "块" : "式") + (index + 1) + ": " + compact;
        }
    }

    public enum StructureKind {
        FRAC("分数"),
        POW("上标"),
        SUB("下标"),
        SQRT("根号"),
        SUM("求和"),
        INT("积分"),
        MATRIX("矩阵"),
        CASES("方程组");

        private final String defaultName;

        StructureKind(String defaultName) {
            this.defaultName = defaultName;
        }

        public String defaultName() {
            return defaultName;
        }
    }

    // LaTeX 公式内部一个可可视化填参修改的结构片段（[start, end) 指向公式正文内的精确区间）
    public record StructureSpan(
            StructureKind kind,
            int start,
            int end,
            String chipLabel,
            List<String> fields,
            int rows,
            int cols,
            String matrixEnv
    ) {
    }

    // 扫描整段多行描述文本中的所有 $$...$$ 与 $...$ 公式，按出现顺序返回
    public static List<FormulaOccurrence> findFormulasInText(@Nullable String text) {
        List<FormulaOccurrence> result = new ArrayList<>();
        if (text == null || text.indexOf('$') < 0) {
            return result;
        }
        int len = text.length();
        int i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < len && text.charAt(i + 1) == '$') {
                i += 2;
                continue;
            }
            if (c == '$') {
                if (text.startsWith("$$", i)) {
                    int close = findClosingDoubleDollar(text, i + 2);
                    if (close > i + 2) {
                        String body = text.substring(i + 2, close).trim();
                        if (!body.isEmpty()) {
                            result.add(new FormulaOccurrence(result.size(), i, close + 2, body, true));
                            i = close + 2;
                            continue;
                        }
                    }
                } else {
                    int close = findClosingSingleDollar(text, i + 1);
                    if (close > i + 1) {
                        String body = text.substring(i + 1, close);
                        if (!body.isBlank()
                                && !Character.isWhitespace(body.charAt(0))
                                && !Character.isWhitespace(body.charAt(body.length() - 1))) {
                            result.add(new FormulaOccurrence(result.size(), i, close + 1, body.trim(), false));
                            i = close + 1;
                            continue;
                        }
                    }
                }
            }
            i++;
        }
        return result;
    }

    // 查找覆盖当前光标位置的公式（光标位于公式首尾 $ 上也命中）
    @Nullable
    public static FormulaOccurrence findFormulaAtCursor(@Nullable String text, int cursorPos) {
        List<FormulaOccurrence> list = findFormulasInText(text);
        for (FormulaOccurrence occ : list) {
            if (cursorPos >= occ.start() && cursorPos <= occ.end()) {
                return occ;
            }
        }
        return null;
    }

    // 扫描单条 LaTeX 公式中的所有可填参结构（按出现顺序返回，支持嵌套结构同时列出）
    public static List<StructureSpan> findStructures(@Nullable String latex) {
        List<StructureSpan> spans = new ArrayList<>();
        if (latex == null || latex.isBlank()) {
            return spans;
        }
        int len = latex.length();
        // 记录已被 \sum / \int 吞并的上下标起始位置，避免重复列成零散的上标/下标胶囊
        List<int[]> consumedRanges = new ArrayList<>();

        for (int i = 0; i < len; i++) {
            char c = latex.charAt(i);
            if (c == '\\') {
                // 1. \frac{num}{den}
                if (matchesCommand(latex, i, "\\frac")) {
                    int p = skipSpaces(latex, i + 5);
                    Group num = readBraceGroup(latex, p);
                    if (num != null) {
                        int p2 = skipSpaces(latex, num.end());
                        Group den = readBraceGroup(latex, p2);
                        if (den != null) {
                            String label = "分数 " + compact(num.content(), 6) + "/" + compact(den.content(), 6);
                            spans.add(new StructureSpan(
                                    StructureKind.FRAC,
                                    i,
                                    den.end(),
                                    label,
                                    List.of(num.content(), den.content()),
                                    1,
                                    2,
                                    ""
                            ));
                            continue;
                        }
                    }
                }

                // 2. \sqrt[n]{expr} 或 \sqrt{expr}
                if (matchesCommand(latex, i, "\\sqrt")) {
                    int p = skipSpaces(latex, i + 5);
                    String rootIndex = "";
                    if (p < len && latex.charAt(p) == '[') {
                        int closeBracket = findMatching(latex, p, '[', ']');
                        if (closeBracket > p) {
                            rootIndex = latex.substring(p + 1, closeBracket).trim();
                            p = skipSpaces(latex, closeBracket + 1);
                        }
                    }
                    Group body = readBraceGroup(latex, p);
                    if (body != null) {
                        String label = (rootIndex.isEmpty() ? "根号 " : (rootIndex + "次根 ")) + compact(body.content(), 8);
                        spans.add(new StructureSpan(
                                StructureKind.SQRT,
                                i,
                                body.end(),
                                label,
                                List.of(body.content(), rootIndex),
                                1,
                                2,
                                ""
                        ));
                        continue;
                    }
                }

                // 3. \sum_{lower}^{upper} 与 \int_{lower}^{upper}
                boolean isSum = matchesCommand(latex, i, "\\sum");
                boolean isInt = !isSum && matchesCommand(latex, i, "\\int");
                if (isSum || isInt) {
                    int cmdLen = 4;
                    int p = skipSpaces(latex, i + cmdLen);
                    String lower = "";
                    String upper = "";
                    int endPos = i + cmdLen;
                    for (int pass = 0; pass < 2; pass++) {
                        int cur = skipSpaces(latex, p);
                        if (cur < len && (latex.charAt(cur) == '_' || latex.charAt(cur) == '^')) {
                            char op = latex.charAt(cur);
                            Group arg = readScriptArg(latex, cur + 1);
                            if (arg != null) {
                                consumedRanges.add(new int[]{cur, arg.end()});
                                if (op == '_') {
                                    lower = arg.content();
                                } else {
                                    upper = arg.content();
                                }
                                p = arg.end();
                                endPos = arg.end();
                                continue;
                            }
                        }
                        break;
                    }
                    if (!lower.isEmpty() || !upper.isEmpty()) {
                        StructureKind kind = isSum ? StructureKind.SUM : StructureKind.INT;
                        String label = kind.defaultName() + " " + compact(lower, 5) + "→" + compact(upper, 5);
                        spans.add(new StructureSpan(
                                kind,
                                i,
                                endPos,
                                label,
                                List.of(lower, upper, ""),
                                1,
                                3,
                                ""
                        ));
                        continue;
                    }
                }

                // 4. \begin{bmatrix|pmatrix|...}...\end{...}
                if (latex.startsWith("\\begin{", i)) {
                    Matcher m = MATRIX_BEGIN_PATTERN.matcher(latex.substring(i));
                    if (m.find()) {
                        String env = m.group(1);
                        String endTag = "\\end{" + env + "}";
                        int endIdx = latex.indexOf(endTag, i + m.end());
                        if (endIdx >= i + m.end()) {
                            String body = latex.substring(i + m.end(), endIdx).trim();
                            MatrixData data = parseMatrixBody(body);
                            String label = "矩阵 " + data.rows + "×" + data.cols;
                            spans.add(new StructureSpan(
                                    StructureKind.MATRIX,
                                    i,
                                    endIdx + endTag.length(),
                                    label,
                                    data.cells,
                                    data.rows,
                                    data.cols,
                                    env
                            ));
                            continue;
                        }
                    }

                    // 5. \begin{cases}...\end{cases}
                    if (latex.startsWith("\\begin{cases}", i)) {
                        String endTag = "\\end{cases}";
                        int endIdx = latex.indexOf(endTag, i + 13);
                        if (endIdx >= i + 13) {
                            String body = latex.substring(i + 13, endIdx).trim();
                            List<String> lines = splitLatexRows(body);
                            if (lines.isEmpty()) {
                                lines = List.of("");
                            }
                            String label = "方程组 " + lines.size() + "行";
                            spans.add(new StructureSpan(
                                    StructureKind.CASES,
                                    i,
                                    endIdx + endTag.length(),
                                    label,
                                    lines,
                                    lines.size(),
                                    1,
                                    "cases"
                            ));
                            continue;
                        }
                    }
                }
            } else if ((c == '^' || c == '_') && !isConsumed(i, consumedRanges)) {
                // 仅把带花括号的 ^{...} / _{...} 或单字符 ^2 / _1 识别为可编辑上下标（避免过于零碎时优先展示带花括号的）
                int next = i + 1;
                if (next < len && latex.charAt(next) == '{') {
                    Group arg = readBraceGroup(latex, next);
                    if (arg != null) {
                        StructureKind kind = c == '^' ? StructureKind.POW : StructureKind.SUB;
                        String label = (c == '^' ? "上标 " : "下标 ") + compact(arg.content(), 8);
                        spans.add(new StructureSpan(
                                kind,
                                i,
                                arg.end(),
                                label,
                                List.of(arg.content()),
                                1,
                                1,
                                ""
                        ));
                    }
                }
            }
        }
        return spans;
    }

    // 根据表单填写的数值重建标准 LaTeX 片段
    public static String buildLatex(
            StructureKind kind,
            List<String> fields,
            int rows,
            int cols,
            String matrixEnv
    ) {
        return switch (kind) {
            case FRAC -> {
                String num = fieldAt(fields, 0, "a");
                String den = fieldAt(fields, 1, "b");
                yield "\\frac{" + num + "}{" + den + "}";
            }
            case POW -> "^{" + fieldAt(fields, 0, "n") + "}";
            case SUB -> "_{" + fieldAt(fields, 0, "i") + "}";
            case SQRT -> {
                String expr = fieldAt(fields, 0, "x");
                String n = fieldAt(fields, 1, "");
                yield n.isEmpty() ? ("\\sqrt{" + expr + "}") : ("\\sqrt[" + n + "]{" + expr + "}");
            }
            case SUM -> buildBigOp("\\sum", fields);
            case INT -> buildBigOp("\\int", fields);
            case MATRIX -> {
                String env = (matrixEnv == null || matrixEnv.isBlank()) ? "bmatrix" : matrixEnv;
                int rCount = Math.max(1, Math.min(4, rows));
                int cCount = Math.max(1, Math.min(4, cols));
                StringBuilder sb = new StringBuilder();
                sb.append("\\begin{").append(env).append("} ");
                for (int r = 0; r < rCount; r++) {
                    if (r > 0) {
                        sb.append(" \\\\ ");
                    }
                    for (int c = 0; c < cCount; c++) {
                        if (c > 0) {
                            sb.append(" & ");
                        }
                        int idx = r * cCount + c;
                        String val = idx < fields.size() ? fields.get(idx).trim() : "";
                        sb.append(val.isEmpty() ? "0" : val);
                    }
                }
                sb.append(" \\end{").append(env).append("}");
                yield sb.toString();
            }
            case CASES -> {
                StringBuilder sb = new StringBuilder();
                sb.append("\\begin{cases} ");
                int added = 0;
                for (String line : fields) {
                    String trimmed = line == null ? "" : line.trim();
                    if (trimmed.isEmpty()) {
                        continue;
                    }
                    if (added > 0) {
                        sb.append(" \\\\ ");
                    }
                    sb.append(trimmed);
                    added++;
                }
                if (added == 0) {
                    sb.append("x + y = 0 \\\\ x - y = 2");
                }
                sb.append(" \\end{cases}");
                yield sb.toString();
            }
        };
    }

    private static String buildBigOp(String op, List<String> fields) {
        String lower = fieldAt(fields, 0, "");
        String upper = fieldAt(fields, 1, "");
        String body = fieldAt(fields, 2, "");
        StringBuilder sb = new StringBuilder(op);
        if (!lower.isEmpty()) {
            sb.append("_{").append(lower).append('}');
        }
        if (!upper.isEmpty()) {
            sb.append("^{").append(upper).append('}');
        }
        if (!body.isEmpty()) {
            sb.append(' ').append(body);
        }
        return sb.toString();
    }

    private static String fieldAt(List<String> fields, int index, String fallback) {
        if (fields == null || index < 0 || index >= fields.size()) {
            return fallback;
        }
        String value = fields.get(index);
        if (value == null) {
            return fallback;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? fallback : trimmed;
    }

    private record Group(String content, int start, int end) {
    }

    private record MatrixData(int rows, int cols, List<String> cells) {
    }

    private static MatrixData parseMatrixBody(String body) {
        List<String> rowStrings = splitLatexRows(body);
        if (rowStrings.isEmpty()) {
            return new MatrixData(2, 2, List.of("1", "0", "0", "1"));
        }
        List<List<String>> parsedRows = new ArrayList<>();
        int maxCols = 1;
        for (String rowStr : rowStrings) {
            List<String> cols = splitUnescaped(rowStr, '&');
            maxCols = Math.max(maxCols, cols.size());
            parsedRows.add(cols);
        }
        int rCount = Math.min(4, Math.max(1, parsedRows.size()));
        int cCount = Math.min(4, Math.max(1, maxCols));
        List<String> flat = new ArrayList<>(rCount * cCount);
        for (int r = 0; r < rCount; r++) {
            List<String> row = parsedRows.get(r);
            for (int c = 0; c < cCount; c++) {
                flat.add(c < row.size() ? row.get(c).trim() : "");
            }
        }
        return new MatrixData(rCount, cCount, flat);
    }

    private static List<String> splitLatexRows(String body) {
        List<String> rows = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        int len = body.length();
        for (int i = 0; i < len; i++) {
            char c = body.charAt(i);
            if (c == '{') {
                depth++;
                cur.append(c);
            } else if (c == '}') {
                depth = Math.max(0, depth - 1);
                cur.append(c);
            } else if (depth == 0 && c == '\\' && i + 1 < len && body.charAt(i + 1) == '\\') {
                rows.add(cur.toString().trim());
                cur.setLength(0);
                i++;
            } else {
                cur.append(c);
            }
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty() || !rows.isEmpty()) {
            if (!tail.isEmpty()) {
                rows.add(tail);
            }
        }
        return rows;
    }

    private static List<String> splitUnescaped(String line, char sep) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length()) {
                cur.append(c).append(line.charAt(i + 1));
                i++;
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0 && c == sep) {
                parts.add(cur.toString().trim());
                cur.setLength(0);
                continue;
            }
            cur.append(c);
        }
        parts.add(cur.toString().trim());
        return parts;
    }

    private static boolean matchesCommand(String text, int index, String cmd) {
        if (!text.startsWith(cmd, index)) {
            return false;
        }
        int after = index + cmd.length();
        return after >= text.length() || !Character.isLetter(text.charAt(after));
    }

    private static int skipSpaces(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    @Nullable
    private static Group readBraceGroup(String s, int start) {
        if (start >= s.length() || s.charAt(start) != '{') {
            return null;
        }
        int close = findMatching(s, start, '{', '}');
        if (close < 0) {
            return null;
        }
        return new Group(s.substring(start + 1, close), start, close + 1);
    }

    @Nullable
    private static Group readScriptArg(String s, int start) {
        int p = skipSpaces(s, start);
        if (p >= s.length()) {
            return null;
        }
        if (s.charAt(p) == '{') {
            return readBraceGroup(s, p);
        }
        if (s.charAt(p) == '\\') {
            int end = p + 1;
            while (end < s.length() && Character.isLetter(s.charAt(end))) {
                end++;
            }
            return new Group(s.substring(p, end), p, end);
        }
        return new Group(s.substring(p, p + 1), p, p + 1);
    }

    private static int findMatching(String s, int openIdx, char openCh, char closeCh) {
        int depth = 0;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == openCh) {
                depth++;
            } else if (c == closeCh) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean isConsumed(int pos, List<int[]> ranges) {
        for (int[] range : ranges) {
            if (pos >= range[0] && pos < range[1]) {
                return true;
            }
        }
        return false;
    }

    private static String compact(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        String c = s.replaceAll("\\s+", "").trim();
        if (c.length() > maxLen) {
            return c.substring(0, Math.max(1, maxLen - 1)) + "…";
        }
        return c;
    }

    private static int findClosingSingleDollar(String text, int start) {
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '\n') {
                return -1;
            }
            if (c == '$') {
                return i;
            }
        }
        return -1;
    }

    private static int findClosingDoubleDollar(String text, int start) {
        for (int i = start; i + 1 < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '$' && text.charAt(i + 1) == '$') {
                return i;
            }
        }
        return -1;
    }
}
