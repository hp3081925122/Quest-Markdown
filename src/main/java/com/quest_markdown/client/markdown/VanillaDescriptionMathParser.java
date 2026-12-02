package com.quest_markdown.client.markdown;

import dev.ftb.mods.ftblibrary.client.util.ClientTextComponentUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 解析普通 FTB Quests 任务描述中的 $...$ 行内公式与 $$...$$ 块级公式，同时保留原有颜色与样式
// 优先基于未经过 FTB TextComponentParser 处理的原始字符串解析，避免 LaTeX 中的 {...}、& 与 \neq 等被误解析或报错
public final class VanillaDescriptionMathParser {
    private static final char TOKEN_START = '\uE000';
    private static final char TOKEN_END = '\uE001';
    private static final Pattern TOKEN_PATTERN = Pattern.compile("\uE000QM(\\d+)\uE001");
    private static final Pattern LEADING_FORMAT_CODES = Pattern.compile("^(?:[&§](?:#[0-9a-fA-F]{6}|[0-9a-fk-orA-FK-OR]))+");

    private VanillaDescriptionMathParser() {
    }

    public sealed interface ParsedVanillaMath permits BlockMath, InlineMath {
    }

    public record BlockMath(String latex, @Nullable Integer color) implements ParsedVanillaMath {
    }

    public record InlineMath(List<MarkdownBlock.InlineRun> runs) implements ParsedVanillaMath {
    }

    // 优先使用 FTB 原始描述行解析，保护 LaTeX 大括号、矩阵对齐符 & 与反斜杠命令不被 FTB TextComponentParser 破坏
    public static Optional<ParsedVanillaMath> parseRawLineIfContainsMath(@Nullable String rawLine) {
        if (rawLine == null || rawLine.indexOf('$') < 0) {
            return Optional.empty();
        }

        // 1. 检查整行块级公式（允许行首携带 FTB 颜色/格式前缀，例如 &a$$...$$）
        String trimmed = rawLine.trim();
        String formatPrefix = "";
        Matcher prefixMatcher = LEADING_FORMAT_CODES.matcher(trimmed);
        if (prefixMatcher.find()) {
            formatPrefix = prefixMatcher.group();
            trimmed = trimmed.substring(prefixMatcher.end()).trim();
        }
        if (trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length() > 4) {
            String latex = trimmed.substring(2, trimmed.length() - 2).trim();
            if (!latex.isEmpty()) {
                Integer color = null;
                if (!formatPrefix.isEmpty()) {
                    Component colorProbe = ClientTextComponentUtils.parse(formatPrefix + "X");
                    color = extractFirstColor(colorProbe);
                }
                return Optional.of(new BlockMath(latex, color));
            }
        }

        // 2. 提取行内公式（支持 $...$ 及行内嵌入的 $$...$$），以占位符保护公式后交给 FTB 解析外围颜色/样式/翻译键
        List<String> extractedFormulas = new ArrayList<>();
        StringBuilder masked = new StringBuilder(rawLine.length());
        int len = rawLine.length();
        int i = 0;

        while (i < len) {
            char c = rawLine.charAt(i);
            if (c == '\\' && i + 1 < len && rawLine.charAt(i + 1) == '$') {
                masked.append('$');
                i += 2;
                continue;
            }
            if (c == '$') {
                boolean doubleDollar = rawLine.startsWith("$$", i);
                if (doubleDollar) {
                    int close = findClosingDoubleDollar(rawLine, i + 2);
                    if (close > i + 2) {
                        String formula = rawLine.substring(i + 2, close).trim();
                        if (!formula.isEmpty()) {
                            int idx = extractedFormulas.size();
                            extractedFormulas.add(formula);
                            masked.append(TOKEN_START).append("QM").append(idx).append(TOKEN_END);
                            i = close + 2;
                            continue;
                        }
                    }
                } else {
                    int close = findClosingDollar(rawLine, i + 1);
                    if (close > i + 1) {
                        String formula = rawLine.substring(i + 1, close);
                        if (!formula.isBlank()
                                && !Character.isWhitespace(formula.charAt(0))
                                && !Character.isWhitespace(formula.charAt(formula.length() - 1))) {
                            int idx = extractedFormulas.size();
                            extractedFormulas.add(formula);
                            masked.append(TOKEN_START).append("QM").append(idx).append(TOKEN_END);
                            i = close + 1;
                            continue;
                        }
                    }
                }
            }
            masked.append(c);
            i++;
        }

        if (extractedFormulas.isEmpty()) {
            return Optional.empty();
        }

        Component parsedSurrounding = ClientTextComponentUtils.parse(masked.toString());
        List<MarkdownBlock.InlineRun> runs = new ArrayList<>();

        parsedSurrounding.visit((style, text) -> {
            if (text == null || text.isEmpty()) {
                return Optional.empty();
            }
            Matcher matcher = TOKEN_PATTERN.matcher(text);
            int last = 0;
            while (matcher.find()) {
                if (matcher.start() > last) {
                    appendPlainRun(text.substring(last, matcher.start()), style, runs);
                }
                int formulaIndex = Integer.parseInt(matcher.group(1));
                if (formulaIndex >= 0 && formulaIndex < extractedFormulas.size()) {
                    runs.add(new MarkdownBlock.InlineRun(
                            extractedFormulas.get(formulaIndex),
                            false,
                            false,
                            false,
                            false,
                            false,
                            true,
                            styleColor(style),
                            null
                    ));
                }
                last = matcher.end();
            }
            if (last < text.length()) {
                appendPlainRun(text.substring(last), style, runs);
            }
            return Optional.empty();
        }, Style.EMPTY);

        return runs.isEmpty() ? Optional.empty() : Optional.of(new InlineMath(runs));
    }

    // 兜底入口：当无法取得原始描述字符串时，退回基于 Component 解析
    public static Optional<ParsedVanillaMath> parseIfContainsMath(Component component) {
        if (component == null) {
            return Optional.empty();
        }
        String plain = component.getString();
        if (plain == null || plain.indexOf('$') < 0) {
            return Optional.empty();
        }

        String trimmed = plain.trim();
        if (trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length() > 4) {
            String latex = trimmed.substring(2, trimmed.length() - 2).trim();
            if (!latex.isEmpty()) {
                Integer dominantColor = extractFirstColor(component);
                return Optional.of(new BlockMath(latex, dominantColor));
            }
        }

        List<StyledSegment> segments = new ArrayList<>();
        component.visit((style, text) -> {
            if (text != null && !text.isEmpty()) {
                segments.add(new StyledSegment(style, text));
            }
            return Optional.empty();
        }, Style.EMPTY);

        List<MarkdownBlock.InlineRun> runs = new ArrayList<>();
        boolean foundMath = false;

        StringBuilder full = new StringBuilder();
        List<Style> charStyles = new ArrayList<>();
        for (StyledSegment seg : segments) {
            for (int i = 0; i < seg.text.length(); i++) {
                full.append(seg.text.charAt(i));
                charStyles.add(seg.style);
            }
        }

        String text = full.toString();
        int len = text.length();
        int i = 0;
        StringBuilder plainBuf = new StringBuilder();
        Style plainStyle = null;

        while (i < len) {
            char c = text.charAt(i);
            Style curStyle = charStyles.get(i);

            if (c == '\\' && i + 1 < len && text.charAt(i + 1) == '$') {
                if (plainStyle != null && !plainStyle.equals(curStyle)) {
                    flushPlain(plainBuf, plainStyle, runs);
                }
                plainStyle = curStyle;
                plainBuf.append('$');
                i += 2;
                continue;
            }

            if (c == '$' && !text.startsWith("$$", i)) {
                int close = findClosingDollar(text, i + 1);
                if (close > i + 1) {
                    String formula = text.substring(i + 1, close);
                    if (!formula.isBlank()
                            && !Character.isWhitespace(formula.charAt(0))
                            && !Character.isWhitespace(formula.charAt(formula.length() - 1))) {
                        flushPlain(plainBuf, plainStyle, runs);
                        plainStyle = null;
                        runs.add(new MarkdownBlock.InlineRun(
                                formula,
                                false,
                                false,
                                false,
                                false,
                                false,
                                true,
                                styleColor(curStyle),
                                null
                        ));
                        foundMath = true;
                        i = close + 1;
                        continue;
                    }
                }
            }

            if (plainStyle != null && !plainStyle.equals(curStyle)) {
                flushPlain(plainBuf, plainStyle, runs);
            }
            plainStyle = curStyle;
            plainBuf.append(c);
            i++;
        }
        flushPlain(plainBuf, plainStyle, runs);

        return foundMath ? Optional.of(new InlineMath(runs)) : Optional.empty();
    }

    private record StyledSegment(Style style, String text) {
    }

    private static void appendPlainRun(String text, @Nullable Style style, List<MarkdownBlock.InlineRun> runs) {
        if (text.isEmpty()) {
            return;
        }
        Style s = style != null ? style : Style.EMPTY;
        runs.add(new MarkdownBlock.InlineRun(
                text,
                s.isBold(),
                s.isItalic(),
                s.isStrikethrough(),
                s.isUnderlined(),
                false,
                false,
                styleColor(s),
                null
        ));
    }

    private static void flushPlain(StringBuilder buf, @Nullable Style style, List<MarkdownBlock.InlineRun> runs) {
        if (buf.isEmpty()) {
            return;
        }
        appendPlainRun(buf.toString(), style, runs);
        buf.setLength(0);
    }

    @Nullable
    private static Integer styleColor(Style style) {
        TextColor tc = style.getColor();
        return tc == null ? null : (0xFF000000 | tc.getValue());
    }

    @Nullable
    private static Integer extractFirstColor(Component component) {
        Integer[] found = new Integer[1];
        component.visit((style, text) -> {
            if (text != null && !text.isBlank()) {
                Integer c = styleColor(style);
                if (c != null) {
                    found[0] = c;
                    return Optional.of(Boolean.TRUE);
                }
            }
            return Optional.empty();
        }, Style.EMPTY);
        return found[0];
    }

    private static int findClosingDollar(String text, int start) {
        for (int idx = start; idx < text.length(); idx++) {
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

    private static int findClosingDoubleDollar(String text, int start) {
        for (int idx = start; idx + 1 < text.length(); idx++) {
            char ch = text.charAt(idx);
            if (ch == '\\') {
                idx++;
                continue;
            }
            if (ch == '$' && text.charAt(idx + 1) == '$') {
                return idx;
            }
        }
        return -1;
    }
}
