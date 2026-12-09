package com.quest_markdown.client.markdown;

import net.minecraft.ChatFormatting;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 轻量级 Markdown 块级与行内解析器，输出结构化 InlineRun 以支持行内代码底框、独立粗体字体与精准表格测宽
public final class MarkdownParser {
    private static final Pattern HEADING_PATTERN = Pattern.compile("^(#{1,6})[ \\t]+(.+?)(?:[ \\t]+#+)?\\s*$");
    private static final Pattern HR_PATTERN = Pattern.compile("^\\s*(?:(?:\\*\\s*){3,}|(?:-\\s*){3,}|(?:_\\s*){3,})\\s*$");
    private static final Pattern UNORDERED_LIST_PATTERN = Pattern.compile("^([ \\t]*)[-*+][ \\t]+(.+)$");
    private static final Pattern ORDERED_LIST_PATTERN = Pattern.compile("^([ \\t]*)(\\d+\\.)[ \\t]+(.+)$");
    private static final Pattern IMAGE_LINE_PATTERN = Pattern.compile("^\\s*!\\[([^\\]]*)\\]\\(([^)]+)\\)\\s*$");
    private static final Pattern TABLE_SEP_CELL_PATTERN = Pattern.compile("^:?-{2,}:?$");

    private MarkdownParser() {
    }

    public static List<MarkdownBlock> parse(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return List.of();
        }

        String normalized = markdown.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        List<MarkdownBlock> blocks = new ArrayList<>();

        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();

            if (trimmed.isEmpty()) {
                i++;
                continue;
            }

            // 代码块 ```（自动识别 ftb 原生描述块、mermaid 流程图与 math/latex 公式块）
            if (trimmed.startsWith("```")) {
                String language = trimmed.substring(3).trim();
                List<String> codeLines = new ArrayList<>();
                i++;
                while (i < lines.length && !lines[i].trim().startsWith("```")) {
                    codeLines.add(lines[i]);
                    i++;
                }
                if (i < lines.length) {
                    i++;
                }
                if (FtbNativeBlockParser.isFtbBlockLanguage(language)) {
                    List<String> entries = FtbNativeBlockParser.splitEntries(codeLines);
                    if (!entries.isEmpty()) {
                        blocks.add(new MarkdownBlock.FtbNativeBlock(entries));
                    }
                } else if ("mermaid".equalsIgnoreCase(language) && MermaidFlowchartRenderer.isSupportedFlowchart(codeLines)) {
                    blocks.add(new MarkdownBlock.MermaidBlock(codeLines));
                } else if ("math".equalsIgnoreCase(language) || "latex".equalsIgnoreCase(language) || "tex".equalsIgnoreCase(language)) {
                    blocks.add(new MarkdownBlock.MathBlock(String.join("\n", codeLines).trim()));
                } else {
                    blocks.add(new MarkdownBlock.CodeBlock(language, codeLines));
                }
                continue;
            }

            // 块级 LaTeX 数学公式 $$ ... $$（支持单行与多行写法）
            if (trimmed.startsWith("$$")) {
                String afterOpen = trimmed.substring(2);
                int sameLineClose = afterOpen.indexOf("$$");
                if (sameLineClose >= 0) {
                    String formula = afterOpen.substring(0, sameLineClose).trim();
                    if (!formula.isEmpty()) {
                        blocks.add(new MarkdownBlock.MathBlock(formula));
                    }
                    i++;
                    continue;
                }
                StringBuilder mathBuf = new StringBuilder();
                if (!afterOpen.isBlank()) {
                    mathBuf.append(afterOpen.trim());
                }
                i++;
                while (i < lines.length) {
                    String cur = lines[i].trim();
                    if (cur.endsWith("$$")) {
                        String beforeClose = cur.substring(0, cur.length() - 2).trim();
                        if (!beforeClose.isEmpty()) {
                            if (!mathBuf.isEmpty()) {
                                mathBuf.append('\n');
                            }
                            mathBuf.append(beforeClose);
                        }
                        i++;
                        break;
                    }
                    if (!mathBuf.isEmpty()) {
                        mathBuf.append('\n');
                    }
                    mathBuf.append(lines[i]);
                    i++;
                }
                if (!mathBuf.isEmpty()) {
                    blocks.add(new MarkdownBlock.MathBlock(mathBuf.toString().trim()));
                }
                continue;
            }

            // 标题 # ~ ######
            Matcher headingMatcher = HEADING_PATTERN.matcher(line);
            if (headingMatcher.matches()) {
                int level = headingMatcher.group(1).length();
                List<MarkdownBlock.InlineRun> runs = parseInlineRuns(
                        headingMatcher.group(2),
                        new InlineState(true, false, false, false, null, null)
                );
                blocks.add(new MarkdownBlock.Heading(level, runs));
                i++;
                continue;
            }

            // 水平分割线 --- / *** / ___
            if (HR_PATTERN.matcher(line).matches()) {
                blocks.add(new MarkdownBlock.HorizontalRule());
                i++;
                continue;
            }

            // 独立图片行 ![alt](src)
            Matcher imageMatcher = IMAGE_LINE_PATTERN.matcher(line);
            if (imageMatcher.matches()) {
                blocks.add(new MarkdownBlock.ImageBlock(imageMatcher.group(1).trim(), imageMatcher.group(2).trim()));
                i++;
                continue;
            }

            // 引用块 >
            if (trimmed.startsWith(">")) {
                List<List<MarkdownBlock.InlineRun>> quoteLines = new ArrayList<>();
                while (i < lines.length && lines[i].trim().startsWith(">")) {
                    String quoteText = lines[i].trim().substring(1);
                    if (quoteText.startsWith(" ")) {
                        quoteText = quoteText.substring(1);
                    }
                    quoteLines.add(parseInlineRuns(
                            quoteText,
                            new InlineState(false, false, false, false, 0xFFB8C4D4, null)
                    ));
                    i++;
                }
                blocks.add(new MarkdownBlock.Blockquote(quoteLines));
                continue;
            }

            // 表格（表头行 + 分隔行）
            if (i + 1 < lines.length && isTableRow(line) && isTableSeparator(lines[i + 1])) {
                List<String> rawHeaders = splitTableRow(line);
                List<MarkdownBlock.Alignment> alignments = parseTableAlignments(lines[i + 1], rawHeaders.size());
                List<List<MarkdownBlock.InlineRun>> headers = new ArrayList<>(rawHeaders.size());
                for (String header : rawHeaders) {
                    headers.add(parseInlineRuns(header, new InlineState(true, false, false, false, 0xFFF0F4FA, null)));
                }
                i += 2;
                List<List<List<MarkdownBlock.InlineRun>>> rows = new ArrayList<>();
                while (i < lines.length && !lines[i].trim().isEmpty() && isTableRow(lines[i])) {
                    List<String> rawCells = splitTableRow(lines[i]);
                    List<List<MarkdownBlock.InlineRun>> rowCells = new ArrayList<>(rawHeaders.size());
                    for (int c = 0; c < rawHeaders.size(); c++) {
                        String cellText = c < rawCells.size() ? rawCells.get(c) : "";
                        rowCells.add(parseInlineRuns(cellText, InlineState.EMPTY));
                    }
                    rows.add(rowCells);
                    i++;
                }
                blocks.add(new MarkdownBlock.TableBlock(headers, alignments, rows));
                continue;
            }

            // 无序列表 - / * / +
            Matcher unorderedMatcher = UNORDERED_LIST_PATTERN.matcher(line);
            if (unorderedMatcher.matches()) {
                int indent = computeIndentLevel(unorderedMatcher.group(1));
                String marker = indent == 0 ? "•" : "◦";
                blocks.add(new MarkdownBlock.ListItem(
                        indent,
                        marker,
                        parseInlineRuns(unorderedMatcher.group(2), InlineState.EMPTY)
                ));
                i++;
                continue;
            }

            // 有序列表 1.
            Matcher orderedMatcher = ORDERED_LIST_PATTERN.matcher(line);
            if (orderedMatcher.matches()) {
                int indent = computeIndentLevel(orderedMatcher.group(1));
                blocks.add(new MarkdownBlock.ListItem(
                        indent,
                        orderedMatcher.group(2),
                        parseInlineRuns(orderedMatcher.group(3), InlineState.EMPTY)
                ));
                i++;
                continue;
            }

            // 普通段落（合并相邻非空普通行）
            StringBuilder paragraph = new StringBuilder(trimmed);
            i++;
            while (i < lines.length) {
                String next = lines[i];
                String nextTrimmed = next.trim();
                if (nextTrimmed.isEmpty()
                        || nextTrimmed.startsWith("```")
                        || nextTrimmed.startsWith("$$")
                        || nextTrimmed.startsWith(">")
                        || HEADING_PATTERN.matcher(next).matches()
                        || HR_PATTERN.matcher(next).matches()
                        || IMAGE_LINE_PATTERN.matcher(next).matches()
                        || UNORDERED_LIST_PATTERN.matcher(next).matches()
                        || ORDERED_LIST_PATTERN.matcher(next).matches()
                        || (i + 1 < lines.length && isTableRow(next) && isTableSeparator(lines[i + 1]))) {
                    break;
                }
                paragraph.append('\n').append(nextTrimmed);
                i++;
            }
            blocks.add(new MarkdownBlock.Paragraph(parseInlineRuns(paragraph.toString(), InlineState.EMPTY)));
        }

        return blocks;
    }

    private record InlineState(
            boolean bold,
            boolean italic,
            boolean strikethrough,
            boolean underlined,
            @Nullable Integer color,
            @Nullable String linkUrl
    ) {
        private static final InlineState EMPTY = new InlineState(false, false, false, false, null, null);

        private InlineState withBold(boolean value) {
            return new InlineState(value, italic, strikethrough, underlined, color, linkUrl);
        }

        private InlineState withItalic(boolean value) {
            return new InlineState(bold, value, strikethrough, underlined, color, linkUrl);
        }

        private InlineState withStrikethrough(boolean value) {
            return new InlineState(bold, italic, value, underlined, color, linkUrl);
        }

        private InlineState withUnderlined(boolean value) {
            return new InlineState(bold, italic, strikethrough, value, color, linkUrl);
        }

        private InlineState withColor(@Nullable Integer value) {
            return new InlineState(bold, italic, strikethrough, underlined, value, linkUrl);
        }

        private InlineState withLink(String url) {
            return new InlineState(bold, italic, strikethrough, true, null, url);
        }
    }

    private static List<MarkdownBlock.InlineRun> parseInlineRuns(String text, InlineState baseState) {
        List<MarkdownBlock.InlineRun> result = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return result;
        }
        parseInlineRecursive(text, baseState, result);
        return result;
    }

    private static void parseInlineRecursive(String text, InlineState baseState, List<MarkdownBlock.InlineRun> out) {
        StringBuilder buffer = new StringBuilder();
        InlineState state = baseState;
        int len = text.length();
        int i = 0;

        while (i < len) {
            char c = text.charAt(i);

            if (c == '\n') {
                flush(buffer, state, out);
                out.add(MarkdownBlock.InlineRun.lineBreak());
                i++;
                continue;
            }

            // 反斜杠转义
            if (c == '\\' && i + 1 < len) {
                buffer.append(text.charAt(i + 1));
                i += 2;
                continue;
            }

            // 兼容 Minecraft / FTB & 颜色与格式码
            if ((c == '&' || c == '§') && i + 1 < len) {
                ChatFormatting formatting = ChatFormatting.getByCode(text.charAt(i + 1));
                if (formatting != null) {
                    flush(buffer, state, out);
                    if (formatting == ChatFormatting.RESET) {
                        state = baseState;
                    } else if (formatting.isColor() && formatting.getColor() != null) {
                        state = state.withColor(0xFF000000 | formatting.getColor());
                    } else if (formatting == ChatFormatting.BOLD) {
                        state = state.withBold(true);
                    } else if (formatting == ChatFormatting.ITALIC) {
                        state = state.withItalic(true);
                    } else if (formatting == ChatFormatting.STRIKETHROUGH) {
                        state = state.withStrikethrough(true);
                    } else if (formatting == ChatFormatting.UNDERLINE) {
                        state = state.withUnderlined(true);
                    }
                    i += 2;
                    continue;
                }
            }

            // 行内代码 `code`（保持内容原样，由渲染器绘制胶囊底框）
            if (c == '`') {
                int end = text.indexOf('`', i + 1);
                if (end > i + 1) {
                    flush(buffer, state, out);
                    String code = text.substring(i + 1, end);
                    out.add(new MarkdownBlock.InlineRun(
                            code,
                            state.bold,
                            false,
                            state.strikethrough,
                            false,
                            true,
                            false,
                            state.color,
                            state.linkUrl
                    ));
                    i = end + 1;
                    continue;
                }
            }

            // 行内 LaTeX 公式 $formula$（避开 $$ 与首尾带空格的普通货币符号）
            if (c == '$' && !text.startsWith("$$", i)) {
                int end = findClosingInlineDollar(text, i + 1);
                if (end > i + 1) {
                    String formula = text.substring(i + 1, end);
                    if (!formula.isBlank() && !Character.isWhitespace(formula.charAt(0))
                            && !Character.isWhitespace(formula.charAt(formula.length() - 1))) {
                        flush(buffer, state, out);
                        out.add(new MarkdownBlock.InlineRun(
                                formula,
                                false,
                                false,
                                false,
                                false,
                                false,
                                true,
                                state.color,
                                state.linkUrl
                        ));
                        i = end + 1;
                        continue;
                    }
                }
            }

            // Wiki 风格任务引用 [[任务ID]] / [[任务ID/页码]] / [[任务ID|自定义文字]]
            if (text.startsWith("[[", i)) {
                int closeDouble = text.indexOf("]]", i + 2);
                if (closeDouble > i + 2) {
                    String inside = text.substring(i + 2, closeDouble);
                    int pipe = inside.indexOf('|');
                    String targetRaw = pipe >= 0 ? inside.substring(0, pipe).trim() : inside.trim();
                    String aliasRaw = pipe >= 0 ? inside.substring(pipe + 1).trim() : "";
                    QuestLinkTarget questTarget = QuestLinkTarget.parseWikiTarget(targetRaw);
                    if (questTarget != null) {
                        flush(buffer, state, out);
                        String canonicalUrl = questTarget.toCanonicalUrl();
                        if (aliasRaw.isEmpty()) {
                            // 空文本 + linkUrl 表示在渲染阶段按当前任务书语言动态解析目标标题
                            out.add(new MarkdownBlock.InlineRun(
                                    "",
                                    state.bold,
                                    state.italic,
                                    state.strikethrough,
                                    true,
                                    false,
                                    false,
                                    null,
                                    canonicalUrl
                            ));
                        } else {
                            parseInlineRecursive(aliasRaw, state.withLink(canonicalUrl), out);
                        }
                        i = closeDouble + 2;
                        continue;
                    }
                }
            }

            // 链接 [label](url)，同时支持空标签任务引用 [](#任务ID) / [](quest:任务ID/页码) 自动显示目标任务标题
            if (c == '[') {
                int closeBracket = text.indexOf(']', i + 1);
                if (closeBracket >= i + 1 && closeBracket + 1 < len && text.charAt(closeBracket + 1) == '(') {
                    int closeParen = text.indexOf(')', closeBracket + 2);
                    if (closeParen > closeBracket + 2) {
                        String label = text.substring(i + 1, closeBracket);
                        String url = text.substring(closeBracket + 2, closeParen).trim();
                        QuestLinkTarget questTarget = QuestLinkTarget.parseLinkUrl(url);
                        if (!label.isEmpty()) {
                            flush(buffer, state, out);
                            String effectiveUrl = questTarget != null ? questTarget.toCanonicalUrl() : url;
                            parseInlineRecursive(label, state.withLink(effectiveUrl), out);
                            i = closeParen + 1;
                            continue;
                        } else if (questTarget != null) {
                            flush(buffer, state, out);
                            out.add(new MarkdownBlock.InlineRun(
                                    "",
                                    state.bold,
                                    state.italic,
                                    state.strikethrough,
                                    true,
                                    false,
                                    false,
                                    null,
                                    questTarget.toCanonicalUrl()
                            ));
                            i = closeParen + 1;
                            continue;
                        }
                    }
                }
            }

            // 粗斜体 ***text***
            if (text.startsWith("***", i)) {
                int end = text.indexOf("***", i + 3);
                if (end > i + 3) {
                    flush(buffer, state, out);
                    parseInlineRecursive(text.substring(i + 3, end), state.withBold(true).withItalic(true), out);
                    i = end + 3;
                    continue;
                }
            }

            // 粗体 **text** 或 __text__
            if (text.startsWith("**", i) || text.startsWith("__", i)) {
                String delim = text.substring(i, i + 2);
                int end = text.indexOf(delim, i + 2);
                if (end > i + 2) {
                    flush(buffer, state, out);
                    parseInlineRecursive(text.substring(i + 2, end), state.withBold(true), out);
                    i = end + 2;
                    continue;
                }
            }

            // 删除线 ~~text~~
            if (text.startsWith("~~", i)) {
                int end = text.indexOf("~~", i + 2);
                if (end > i + 2) {
                    flush(buffer, state, out);
                    parseInlineRecursive(text.substring(i + 2, end), state.withStrikethrough(true), out);
                    i = end + 2;
                    continue;
                }
            }

            // 斜体 *text* 或 _text_
            if (c == '*' || c == '_') {
                int end = text.indexOf(c, i + 1);
                if (end > i + 1 && text.charAt(i + 1) != ' ') {
                    flush(buffer, state, out);
                    parseInlineRecursive(text.substring(i + 1, end), state.withItalic(true), out);
                    i = end + 1;
                    continue;
                }
            }

            buffer.append(c);
            i++;
        }

        flush(buffer, state, out);
    }

    private static int findClosingInlineDollar(String text, int startIndex) {
        for (int idx = startIndex; idx < text.length(); idx++) {
            char ch = text.charAt(idx);
            if (ch == '\\') {
                idx++;
                continue;
            }
            if (ch == '\n') {
                return -1;
            }
            if (ch == '$') {
                return idx;
            }
        }
        return -1;
    }

    private static void flush(StringBuilder buffer, InlineState state, List<MarkdownBlock.InlineRun> out) {
        if (!buffer.isEmpty()) {
            out.add(new MarkdownBlock.InlineRun(
                    buffer.toString(),
                    state.bold,
                    state.italic,
                    state.strikethrough,
                    state.underlined,
                    false,
                    false,
                    state.color,
                    state.linkUrl
            ));
            buffer.setLength(0);
        }
    }

    private static int computeIndentLevel(String whitespace) {
        int spaces = 0;
        for (int idx = 0; idx < whitespace.length(); idx++) {
            spaces += whitespace.charAt(idx) == '\t' ? 2 : 1;
        }
        return Math.min(3, spaces / 2);
    }

    private static boolean isTableRow(String line) {
        return line.contains("|");
    }

    private static boolean isTableSeparator(String line) {
        if (!line.contains("|")) {
            return false;
        }
        List<String> cells = splitTableRow(line);
        if (cells.isEmpty()) {
            return false;
        }
        for (String cell : cells) {
            if (!TABLE_SEP_CELL_PATTERN.matcher(cell.trim()).matches()) {
                return false;
            }
        }
        return true;
    }

    // 拆分表格单元格：忽略反引号行内代码、[[ID|别名]] 任务引用以及 \| 转义中的竖线
    private static List<String> splitTableRow(String line) {
        String s = line.trim();
        if (s.startsWith("|")) {
            s = s.substring(1);
        }
        if (s.endsWith("|") && !isEscapedPipeAtEnd(s)) {
            s = s.substring(0, s.length() - 1);
        }

        List<String> result = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inCode = false;
        int wikiDepth = 0;
        for (int idx = 0; idx < s.length(); idx++) {
            char ch = s.charAt(idx);
            if (ch == '\\' && idx + 1 < s.length() && s.charAt(idx + 1) == '|') {
                cell.append('|');
                idx++;
                continue;
            }
            if (ch == '`') {
                inCode = !inCode;
                cell.append(ch);
                continue;
            }
            if (!inCode) {
                if (ch == '[' && idx + 1 < s.length() && s.charAt(idx + 1) == '[') {
                    wikiDepth++;
                    cell.append("[[");
                    idx++;
                    continue;
                }
                if (ch == ']' && wikiDepth > 0 && idx + 1 < s.length() && s.charAt(idx + 1) == ']') {
                    wikiDepth--;
                    cell.append("]]");
                    idx++;
                    continue;
                }
                if (ch == '|' && wikiDepth == 0) {
                    result.add(cell.toString().trim());
                    cell.setLength(0);
                    continue;
                }
            }
            cell.append(ch);
        }
        result.add(cell.toString().trim());
        return result;
    }

    private static boolean isEscapedPipeAtEnd(String text) {
        int backslashes = 0;
        for (int idx = text.length() - 2; idx >= 0 && text.charAt(idx) == '\\'; idx--) {
            backslashes++;
        }
        return (backslashes & 1) == 1;
    }

    private static List<MarkdownBlock.Alignment> parseTableAlignments(String sepLine, int colCount) {
        List<String> cells = splitTableRow(sepLine);
        List<MarkdownBlock.Alignment> alignments = new ArrayList<>(colCount);
        for (int i = 0; i < colCount; i++) {
            String spec = i < cells.size() ? cells.get(i).trim() : "";
            boolean left = spec.startsWith(":");
            boolean right = spec.endsWith(":");
            if (left && right) {
                alignments.add(MarkdownBlock.Alignment.CENTER);
            } else if (right) {
                alignments.add(MarkdownBlock.Alignment.RIGHT);
            } else {
                alignments.add(MarkdownBlock.Alignment.LEFT);
            }
        }
        return alignments;
    }
}
