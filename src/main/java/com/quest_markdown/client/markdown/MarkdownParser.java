package com.quest_markdown.client.markdown;

import net.minecraft.ChatFormatting;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 轻量级 Markdown 块级与行内解析器：支持富文本样式、真彩色 &#RRGGBB、任务引用、行内物品、悬停提示、Callout、复选框、按键胶囊与可点击/缩放图片
public final class MarkdownParser {
    private static final Pattern HEADING_PATTERN = Pattern.compile("^(#{1,6})[ \\t]+(.+?)(?:[ \\t]+#+)?\\s*$");
    private static final Pattern HR_PATTERN = Pattern.compile("^\\s*(?:(?:\\*\\s*){3,}|(?:-\\s*){3,}|(?:_\\s*){3,})\\s*$");
    private static final Pattern UNORDERED_LIST_PATTERN = Pattern.compile("^([ \\t]*)[-*+][ \\t]+(.+)$");
    private static final Pattern ORDERED_LIST_PATTERN = Pattern.compile("^([ \\t]*)(\\d+\\.)[ \\t]+(.+)$");
    private static final Pattern CHECKBOX_PREFIX_PATTERN = Pattern.compile("^\\[([ xX])\\][ \\t]+(.*)$");
    private static final Pattern CALLOUT_HEADER_PATTERN = Pattern.compile("^\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\\](?:[ \\t]+(.+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMAGE_LINE_PATTERN = Pattern.compile("^\\s*!\\[([^\\]]*)\\]\\((.+)\\)\\s*$");
    private static final Pattern CLICKABLE_IMAGE_LINE_PATTERN = Pattern.compile("^\\s*\\[!\\[([^\\]]*)\\]\\(([^)]+)\\)\\]\\((.+)\\)\\s*$");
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
                        new InlineState(true, false, false, false, null, null, null)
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

            // 独立可点击图片行 [![alt](imgSpec)](linkSpec)
            Matcher clickableImgMatcher = CLICKABLE_IMAGE_LINE_PATTERN.matcher(line);
            if (clickableImgMatcher.matches()) {
                String alt = clickableImgMatcher.group(1).trim();
                MarkdownLinkAction.ParsedImageSpec imgSpec = MarkdownLinkAction.parseImageSpec(clickableImgMatcher.group(2));
                ResolvedLink resolvedLink = resolveLinkSpec(clickableImgMatcher.group(3));
                String effectiveHover = resolvedLink.hoverText != null ? resolvedLink.hoverText : imgSpec.hoverText();
                blocks.add(new MarkdownBlock.ImageBlock(
                        alt,
                        imgSpec.source(),
                        imgSpec.requestedWidth(),
                        imgSpec.requestedHeight(),
                        imgSpec.alignment(),
                        resolvedLink.url,
                        effectiveHover
                ));
                i++;
                continue;
            }

            // 独立图片行 ![alt](imgSpec)（支持 =WxH 尺寸、#left/#center/#right 对齐与 "悬停提示"）
            Matcher imageMatcher = IMAGE_LINE_PATTERN.matcher(line);
            if (imageMatcher.matches()) {
                String alt = imageMatcher.group(1).trim();
                MarkdownLinkAction.ParsedImageSpec imgSpec = MarkdownLinkAction.parseImageSpec(imageMatcher.group(2));
                blocks.add(new MarkdownBlock.ImageBlock(
                        alt,
                        imgSpec.source(),
                        imgSpec.requestedWidth(),
                        imgSpec.requestedHeight(),
                        imgSpec.alignment(),
                        null,
                        imgSpec.hoverText()
                ));
                i++;
                continue;
            }

            // 引用块 > 及 GitHub / Obsidian 风格 Callout（> [!NOTE] / [!TIP] / [!IMPORTANT] / [!WARNING] / [!CAUTION]）
            if (trimmed.startsWith(">")) {
                List<String> rawQuoteLines = new ArrayList<>();
                while (i < lines.length && lines[i].trim().startsWith(">")) {
                    String quoteText = lines[i].trim().substring(1);
                    if (quoteText.startsWith(" ")) {
                        quoteText = quoteText.substring(1);
                    }
                    rawQuoteLines.add(quoteText);
                    i++;
                }

                MarkdownBlock.CalloutType calloutType = MarkdownBlock.CalloutType.NONE;
                String calloutTitle = null;
                int startIdx = 0;
                if (!rawQuoteLines.isEmpty()) {
                    Matcher calloutMatcher = CALLOUT_HEADER_PATTERN.matcher(rawQuoteLines.get(0).trim());
                    if (calloutMatcher.matches()) {
                        calloutType = parseCalloutType(calloutMatcher.group(1));
                        String customTitle = calloutMatcher.group(2);
                        if (customTitle != null && !customTitle.isBlank()) {
                            calloutTitle = customTitle.trim();
                        }
                        startIdx = 1;
                    }
                }

                int quoteBaseColor = calloutType == MarkdownBlock.CalloutType.NONE ? 0xFFB8C4D4 : 0xFFD6E0EC;
                InlineState quoteBaseState = new InlineState(false, false, false, false, quoteBaseColor, null, null);
                List<List<MarkdownBlock.InlineRun>> quoteLines = new ArrayList<>();
                for (int q = startIdx; q < rawQuoteLines.size(); q++) {
                    quoteLines.add(parseInlineRuns(rawQuoteLines.get(q), quoteBaseState));
                }
                blocks.add(new MarkdownBlock.Blockquote(quoteLines, calloutType, calloutTitle));
                continue;
            }

            // 表格（表头行 + 分隔行）
            if (i + 1 < lines.length && isTableRow(line) && isTableSeparator(lines[i + 1])) {
                List<String> rawHeaders = splitTableRow(line);
                List<MarkdownBlock.Alignment> alignments = parseTableAlignments(lines[i + 1], rawHeaders.size());
                List<List<MarkdownBlock.InlineRun>> headers = new ArrayList<>(rawHeaders.size());
                for (String header : rawHeaders) {
                    headers.add(parseInlineRuns(header, new InlineState(true, false, false, false, 0xFFF0F4FA, null, null)));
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

            // 无序列表 - / * / +（含任务清单复选框 - [ ] / - [x]）
            Matcher unorderedMatcher = UNORDERED_LIST_PATTERN.matcher(line);
            if (unorderedMatcher.matches()) {
                int indent = computeIndentLevel(unorderedMatcher.group(1));
                String marker = indent == 0 ? "•" : "◦";
                String body = unorderedMatcher.group(2);
                MarkdownBlock.CheckState checkState = MarkdownBlock.CheckState.NONE;
                Matcher checkMatcher = CHECKBOX_PREFIX_PATTERN.matcher(body);
                if (checkMatcher.matches()) {
                    checkState = " ".equals(checkMatcher.group(1))
                            ? MarkdownBlock.CheckState.UNCHECKED
                            : MarkdownBlock.CheckState.CHECKED;
                    body = checkMatcher.group(2);
                }
                blocks.add(new MarkdownBlock.ListItem(
                        indent,
                        marker,
                        parseInlineRuns(body, InlineState.EMPTY),
                        checkState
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
                        parseInlineRuns(orderedMatcher.group(3), InlineState.EMPTY),
                        MarkdownBlock.CheckState.NONE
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
                        || CLICKABLE_IMAGE_LINE_PATTERN.matcher(next).matches()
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

    private record ResolvedLink(
            @Nullable String url,
            @Nullable String hoverText,
            @Nullable MarkdownLinkAction.ParsedAction action
    ) {
    }

    private static ResolvedLink resolveLinkSpec(String rawSpec) {
        MarkdownLinkAction.ParsedLinkSpec spec = MarkdownLinkAction.parseLinkSpec(rawSpec);
        MarkdownLinkAction.ParsedAction action = MarkdownLinkAction.parse(spec.url());
        if (action == null) {
            return new ResolvedLink(spec.url().isEmpty() ? null : spec.url(), spec.title(), null);
        }
        return switch (action.kind()) {
            case QUEST -> new ResolvedLink(action.questTarget().toCanonicalUrl(), spec.title(), action);
            case ITEM -> new ResolvedLink("item:" + action.payload(), spec.title(), action);
            case RECIPE -> new ResolvedLink("recipe:" + action.payload(), spec.title(), action);
            case HOVER_ONLY -> {
                String tip = !action.payload().isEmpty() ? action.payload() : spec.title();
                if (tip == null || tip.isEmpty()) {
                    yield new ResolvedLink(null, null, null);
                }
                yield new ResolvedLink("hover:" + tip, tip, new MarkdownLinkAction.ParsedAction(MarkdownLinkAction.Kind.HOVER_ONLY, tip, null));
            }
            default -> new ResolvedLink(spec.url(), spec.title(), action);
        };
    }

    private static MarkdownBlock.CalloutType parseCalloutType(String raw) {
        return switch (raw.toUpperCase(Locale.ROOT)) {
            case "NOTE" -> MarkdownBlock.CalloutType.NOTE;
            case "TIP" -> MarkdownBlock.CalloutType.TIP;
            case "IMPORTANT" -> MarkdownBlock.CalloutType.IMPORTANT;
            case "WARNING" -> MarkdownBlock.CalloutType.WARNING;
            case "CAUTION" -> MarkdownBlock.CalloutType.CAUTION;
            default -> MarkdownBlock.CalloutType.NONE;
        };
    }

    private record InlineState(
            boolean bold,
            boolean italic,
            boolean strikethrough,
            boolean underlined,
            @Nullable Integer color,
            @Nullable String linkUrl,
            @Nullable String hoverText
    ) {
        private static final InlineState EMPTY = new InlineState(false, false, false, false, null, null, null);

        private InlineState withBold(boolean value) {
            return new InlineState(value, italic, strikethrough, underlined, color, linkUrl, hoverText);
        }

        private InlineState withItalic(boolean value) {
            return new InlineState(bold, value, strikethrough, underlined, color, linkUrl, hoverText);
        }

        private InlineState withStrikethrough(boolean value) {
            return new InlineState(bold, italic, value, underlined, color, linkUrl, hoverText);
        }

        private InlineState withUnderlined(boolean value) {
            return new InlineState(bold, italic, strikethrough, value, color, linkUrl, hoverText);
        }

        private InlineState withColor(@Nullable Integer value) {
            return new InlineState(bold, italic, strikethrough, underlined, value, linkUrl, hoverText);
        }

        private InlineState withLink(String url, @Nullable String hover) {
            return new InlineState(bold, italic, strikethrough, true, null, url, hover);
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

            // 兼容 FTB Library 十六进制真彩色码 &#RRGGBB / §#RRGGBB
            if ((c == '&' || c == '§') && i + 7 < len && text.charAt(i + 1) == '#') {
                Integer rgb = parseHexColor6(text, i + 2);
                if (rgb != null) {
                    flush(buffer, state, out);
                    state = state.withColor(0xFF000000 | rgb);
                    i += 8;
                    continue;
                }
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
                            state.linkUrl,
                            state.hoverText,
                            null,
                            false,
                            false,
                            null
                    ));
                    i = end + 1;
                    continue;
                }
            }

            // 按键胶囊 <kbd>Shift</kbd>（大小写不敏感）
            if (c == '<' && regionMatchesIgnoreCase(text, i, "<kbd>")) {
                int closeTag = indexOfIgnoreCase(text, "</kbd>", i + 5);
                if (closeTag > i + 5) {
                    String keyText = text.substring(i + 5, closeTag).trim();
                    if (!keyText.isEmpty()) {
                        flush(buffer, state, out);
                        out.add(new MarkdownBlock.InlineRun(
                                keyText,
                                state.bold,
                                false,
                                state.strikethrough,
                                false,
                                false,
                                false,
                                state.color,
                                state.linkUrl,
                                state.hoverText,
                                null,
                                false,
                                true,
                                null
                        ));
                        i = closeTag + 6;
                        continue;
                    }
                }
            }

            // 动态按键绑定 {keybind:key.jump} / {key:key.ftbquests.quests}
            if (c == '{') {
                int closeBrace = text.indexOf('}', i + 1);
                if (closeBrace > i + 1) {
                    String insideBrace = text.substring(i + 1, closeBrace).trim();
                    String keybindName = null;
                    if (regionMatchesIgnoreCase(insideBrace, 0, "keybind:")) {
                        keybindName = insideBrace.substring("keybind:".length()).trim();
                    } else if (regionMatchesIgnoreCase(insideBrace, 0, "key:")) {
                        keybindName = insideBrace.substring("key:".length()).trim();
                    }
                    if (keybindName != null && !keybindName.isEmpty() && !keybindName.contains(" ")) {
                        flush(buffer, state, out);
                        out.add(new MarkdownBlock.InlineRun(
                                "",
                                state.bold,
                                false,
                                state.strikethrough,
                                false,
                                false,
                                false,
                                state.color,
                                state.linkUrl,
                                state.hoverText,
                                null,
                                false,
                                true,
                                keybindName
                        ));
                        i = closeBrace + 1;
                        continue;
                    }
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
                                state.linkUrl,
                                state.hoverText,
                                null,
                                false,
                                false,
                                null
                        ));
                        i = end + 1;
                        continue;
                    }
                }
            }

            // 行内物品图标 ![alt](item:modid:name)（可在段落与表格单元格内嵌渲染迷你物品图标 + 物品悬停提示 + 点击查配方）
            if (c == '!' && i + 1 < len && text.charAt(i + 1) == '[') {
                int closeBracket = text.indexOf(']', i + 2);
                if (closeBracket >= i + 2 && closeBracket + 1 < len && text.charAt(closeBracket + 1) == '(') {
                    int closeParen = findClosingLinkParen(text, closeBracket + 2);
                    if (closeParen > closeBracket + 2) {
                        String rawImgSpec = text.substring(closeBracket + 2, closeParen);
                        MarkdownLinkAction.ParsedImageSpec imgSpec = MarkdownLinkAction.parseImageSpec(rawImgSpec);
                        String srcLower = imgSpec.source().toLowerCase(Locale.ROOT);
                        if (srcLower.startsWith("item:")) {
                            String itemId = MarkdownLinkAction.normalizeItemId(imgSpec.source().substring("item:".length()));
                            if (itemId != null) {
                                flush(buffer, state, out);
                                String canonicalUrl = state.linkUrl != null ? state.linkUrl : ("item:" + itemId);
                                String effectiveHover = imgSpec.hoverText() != null ? imgSpec.hoverText() : state.hoverText;
                                out.add(new MarkdownBlock.InlineRun(
                                        "",
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        null,
                                        canonicalUrl,
                                        effectiveHover,
                                        itemId,
                                        false,
                                        false,
                                        null
                                ));
                                i = closeParen + 1;
                                continue;
                            }
                        }
                    }
                }
            }

            // Wiki 风格简写：[[item:物品ID]] / [[item:物品ID|自定义文字]] 与 [[任务ID]] / [[任务ID/页码]] / [[任务ID|自定义文字]]
            if (text.startsWith("[[", i)) {
                int closeDouble = text.indexOf("]]", i + 2);
                if (closeDouble > i + 2) {
                    String inside = text.substring(i + 2, closeDouble);
                    int pipe = inside.indexOf('|');
                    String targetRaw = pipe >= 0 ? inside.substring(0, pipe).trim() : inside.trim();
                    String aliasRaw = pipe >= 0 ? inside.substring(pipe + 1).trim() : "";

                    if (regionMatchesIgnoreCase(targetRaw, 0, "item:")) {
                        String itemId = MarkdownLinkAction.normalizeItemId(targetRaw.substring("item:".length()));
                        if (itemId != null) {
                            flush(buffer, state, out);
                            String canonicalUrl = "item:" + itemId;
                            if (aliasRaw.isEmpty()) {
                                out.add(new MarkdownBlock.InlineRun(
                                        "",
                                        state.bold,
                                        state.italic,
                                        state.strikethrough,
                                        true,
                                        false,
                                        false,
                                        null,
                                        canonicalUrl,
                                        state.hoverText,
                                        itemId,
                                        true,
                                        false,
                                        null
                                ));
                            } else {
                                out.add(new MarkdownBlock.InlineRun(
                                        "",
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        null,
                                        canonicalUrl,
                                        state.hoverText,
                                        itemId,
                                        false,
                                        false,
                                        null
                                ));
                                parseInlineRecursive(aliasRaw, state.withLink(canonicalUrl, state.hoverText), out);
                            }
                            i = closeDouble + 2;
                            continue;
                        }
                    }

                    QuestLinkTarget questTarget = QuestLinkTarget.parseWikiTarget(targetRaw);
                    if (questTarget != null) {
                        flush(buffer, state, out);
                        String canonicalUrl = questTarget.toCanonicalUrl();
                        if (aliasRaw.isEmpty()) {
                            out.add(new MarkdownBlock.InlineRun(
                                    "",
                                    state.bold,
                                    state.italic,
                                    state.strikethrough,
                                    true,
                                    false,
                                    false,
                                    null,
                                    canonicalUrl,
                                    state.hoverText,
                                    null,
                                    true,
                                    false,
                                    null
                            ));
                        } else {
                            parseInlineRecursive(aliasRaw, state.withLink(canonicalUrl, state.hoverText), out);
                        }
                        i = closeDouble + 2;
                        continue;
                    }
                }
            }

            // 链接 [label](url "可选悬停提示")，兼容任务引用、物品链接、copy/suggest/recipe/docs/hover/command 等协议
            if (c == '[') {
                int closeBracket = text.indexOf(']', i + 1);
                if (closeBracket >= i + 1 && closeBracket + 1 < len && text.charAt(closeBracket + 1) == '(') {
                    int closeParen = findClosingLinkParen(text, closeBracket + 2);
                    if (closeParen > closeBracket + 2) {
                        String label = text.substring(i + 1, closeBracket);
                        String rawSpec = text.substring(closeBracket + 2, closeParen);
                        ResolvedLink resolved = resolveLinkSpec(rawSpec);
                        if (resolved.url != null) {
                            if (!label.isEmpty()) {
                                flush(buffer, state, out);
                                if (resolved.action != null && resolved.action.kind() == MarkdownLinkAction.Kind.ITEM) {
                                    out.add(new MarkdownBlock.InlineRun(
                                            "",
                                            false,
                                            false,
                                            false,
                                            false,
                                            false,
                                            false,
                                            null,
                                            resolved.url,
                                            resolved.hoverText,
                                            resolved.action.payload(),
                                            false,
                                            false,
                                            null
                                    ));
                                }
                                parseInlineRecursive(label, state.withLink(resolved.url, resolved.hoverText), out);
                                i = closeParen + 1;
                                continue;
                            } else if (resolved.action != null
                                    && (resolved.action.kind() == MarkdownLinkAction.Kind.QUEST
                                    || resolved.action.kind() == MarkdownLinkAction.Kind.ITEM)) {
                                flush(buffer, state, out);
                                String autoItemId = resolved.action.kind() == MarkdownLinkAction.Kind.ITEM
                                        ? resolved.action.payload()
                                        : null;
                                out.add(new MarkdownBlock.InlineRun(
                                        "",
                                        state.bold,
                                        state.italic,
                                        state.strikethrough,
                                        true,
                                        false,
                                        false,
                                        null,
                                        resolved.url,
                                        resolved.hoverText,
                                        autoItemId,
                                        true,
                                        false,
                                        null
                                ));
                                i = closeParen + 1;
                                continue;
                            }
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

    // 匹配链接的闭合右括号，优先识别成对嵌套括号与引号标题，若引号未闭合（如英文撇号 Don't）自动回退为纯括号平衡扫描
    private static int findClosingLinkParen(String text, int startIndex) {
        int depth = 1;
        char inQuote = 0;
        for (int idx = startIndex; idx < text.length(); idx++) {
            char ch = text.charAt(idx);
            if (ch == '\n') {
                break;
            }
            if (ch == '\\' && idx + 1 < text.length()) {
                idx++;
                continue;
            }
            if (inQuote != 0) {
                if (ch == inQuote) {
                    inQuote = 0;
                }
                continue;
            }
            if (ch == '"' || (ch == '\'' && idx > startIndex && Character.isWhitespace(text.charAt(idx - 1)))) {
                inQuote = ch;
            } else if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    return idx;
                }
            }
        }
        // 回退：忽略引号，仅按括号配平查找闭合右括号
        depth = 1;
        for (int idx = startIndex; idx < text.length(); idx++) {
            char ch = text.charAt(idx);
            if (ch == '\n') {
                return -1;
            }
            if (ch == '\\' && idx + 1 < text.length()) {
                idx++;
                continue;
            }
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    return idx;
                }
            }
        }
        return -1;
    }

    private static @Nullable Integer parseHexColor6(String text, int startIndex) {
        int value = 0;
        for (int k = 0; k < 6; k++) {
            int digit = Character.digit(text.charAt(startIndex + k), 16);
            if (digit < 0) {
                return null;
            }
            value = (value << 4) | digit;
        }
        return value;
    }

    private static boolean regionMatchesIgnoreCase(String text, int offset, String prefix) {
        return text.regionMatches(true, offset, prefix, 0, prefix.length());
    }

    private static int indexOfIgnoreCase(String text, String needle, int fromIndex) {
        int limit = text.length() - needle.length();
        for (int i = Math.max(0, fromIndex); i <= limit; i++) {
            if (text.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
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
                    state.linkUrl,
                    state.hoverText,
                    null,
                    false,
                    false,
                    null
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

    // 拆分表格单元格：忽略反引号行内代码、[[ID|别名]] 任务/物品引用以及 \| 转义中的竖线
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
