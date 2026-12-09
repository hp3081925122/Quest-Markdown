package com.quest_markdown.client.markdown;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 纯 Java 解析 Markdown 链接目标协议、标准链接悬停标题、行内物品 ID 以及图片尺寸/对齐参数（三版本共用）
public final class MarkdownLinkAction {
    private static final Pattern ITEM_ID_PATTERN = Pattern.compile("^(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+$");
    private static final Pattern SIZE_TOKEN_PATTERN = Pattern.compile("^=(\\d+)?(?:x(\\d+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_ALIGN_PATTERN = Pattern.compile("#(left|center|right)$", Pattern.CASE_INSENSITIVE);

    public enum Kind {
        QUEST,
        ITEM,
        RECIPE,
        COPY,
        SUGGEST,
        COMMAND,
        DOCS,
        HOVER_ONLY,
        CUSTOM,
        EXTERNAL
    }

    public record ParsedAction(
            Kind kind,
            String payload,
            @Nullable QuestLinkTarget questTarget
    ) {
    }

    public record ParsedLinkSpec(
            String url,
            @Nullable String title
    ) {
    }

    public record ParsedImageSpec(
            String source,
            @Nullable Integer requestedWidth,
            @Nullable Integer requestedHeight,
            MarkdownBlock.Alignment alignment,
            @Nullable String hoverText
    ) {
    }

    private MarkdownLinkAction() {
    }

    // 将任意 Markdown 链接地址分类为结构化动作（兼容 quest:/ftbq:/#ID、item:/recipe:/jei:、copy:、suggest:、command:、docs:、hover: 与普通外链）
    public static @Nullable ParsedAction parse(@Nullable String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        QuestLinkTarget questTarget = QuestLinkTarget.parseLinkUrl(trimmed);
        if (questTarget != null) {
            return new ParsedAction(Kind.QUEST, questTarget.toCanonicalUrl(), questTarget);
        }

        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("copy:")) {
            String payload = trimmed.substring("copy:".length());
            return payload.isEmpty() ? null : new ParsedAction(Kind.COPY, payload, null);
        }
        if (lower.startsWith("clipboard:")) {
            String payload = trimmed.substring("clipboard:".length());
            return payload.isEmpty() ? null : new ParsedAction(Kind.COPY, payload, null);
        }
        if (lower.startsWith("suggest:")) {
            String payload = trimmed.substring("suggest:".length());
            return payload.isEmpty() ? null : new ParsedAction(Kind.SUGGEST, payload, null);
        }
        if (lower.startsWith("command:")) {
            String payload = trimmed.substring("command:".length()).trim();
            return payload.isEmpty() ? null : new ParsedAction(Kind.COMMAND, payload, null);
        }
        if (lower.startsWith("item:")) {
            String itemId = normalizeItemId(trimmed.substring("item:".length()));
            return itemId != null ? new ParsedAction(Kind.ITEM, itemId, null) : null;
        }
        if (lower.startsWith("recipe:")) {
            String itemId = normalizeItemId(trimmed.substring("recipe:".length()));
            return itemId != null ? new ParsedAction(Kind.RECIPE, itemId, null) : null;
        }
        if (lower.startsWith("jei:")) {
            String itemId = normalizeItemId(trimmed.substring("jei:".length()));
            return itemId != null ? new ParsedAction(Kind.RECIPE, itemId, null) : null;
        }
        if (lower.startsWith("docs:")) {
            String payload = trimmed.substring("docs:".length()).trim();
            return payload.isEmpty() ? null : new ParsedAction(Kind.DOCS, payload, null);
        }
        if (lower.startsWith("hover:")) {
            String payload = trimmed.substring("hover:".length()).trim();
            return payload.isEmpty() ? null : new ParsedAction(Kind.HOVER_ONLY, payload, null);
        }
        if ("#".equals(trimmed)) {
            return new ParsedAction(Kind.HOVER_ONLY, "", null);
        }
        if (lower.startsWith("custom:")) {
            String payload = trimmed.substring("custom:".length()).trim();
            return payload.isEmpty() ? null : new ParsedAction(Kind.CUSTOM, payload, null);
        }
        return new ParsedAction(Kind.EXTERNAL, trimmed, null);
    }

    // 校验并规范化物品 ID（允许省略默认命名空间，例如 diamond -> minecraft:diamond）
    public static @Nullable String normalizeItemId(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || !ITEM_ID_PATTERN.matcher(trimmed).matches()) {
            return null;
        }
        return trimmed.contains(":") ? trimmed : ("minecraft:" + trimmed);
    }

    // 判断是否为允许包含空格与引号的自由负载协议（避免把指令参数中的引号误拆成 Markdown 链接 title）
    public static boolean isFreeTextPayloadScheme(@Nullable String raw) {
        if (raw == null) {
            return false;
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("copy:")
                || lower.startsWith("clipboard:")
                || lower.startsWith("suggest:")
                || lower.startsWith("command:")
                || lower.startsWith("hover:");
    }

    // 解析标准 Markdown 链接括号内文本：url 或 url "悬停提示" / url '悬停提示'
    public static ParsedLinkSpec parseLinkSpec(String rawSpec) {
        if (rawSpec == null) {
            return new ParsedLinkSpec("", null);
        }
        String trimmed = rawSpec.trim();
        if (trimmed.isEmpty() || isFreeTextPayloadScheme(trimmed)) {
            return new ParsedLinkSpec(trimmed, null);
        }

        // 支持 <url> "title" 形式
        if (trimmed.startsWith("<")) {
            int closeAngle = trimmed.indexOf('>');
            if (closeAngle > 1) {
                String url = trimmed.substring(1, closeAngle).trim();
                String rest = trimmed.substring(closeAngle + 1).trim();
                String title = unquoteTitle(rest);
                return new ParsedLinkSpec(url, title);
            }
        }

        // 查找空白后紧跟的 "..." 或 '...' 标题
        int firstSpace = findFirstWhitespace(trimmed);
        if (firstSpace > 0) {
            String candidateUrl = trimmed.substring(0, firstSpace).trim();
            String rest = trimmed.substring(firstSpace + 1).trim();
            String title = unquoteTitle(rest);
            if (title != null) {
                return new ParsedLinkSpec(candidateUrl, title);
            }
        }
        return new ParsedLinkSpec(trimmed, null);
    }

    // 解析 Markdown 图片参数：支持路径、=WxH / =W / =xH 尺寸提示、#left/#center/#right 对齐以及末尾 "悬停提示"
    public static ParsedImageSpec parseImageSpec(String rawSpec) {
        if (rawSpec == null) {
            return new ParsedImageSpec("", null, null, MarkdownBlock.Alignment.CENTER, null);
        }
        String working = rawSpec.trim();
        String hoverText = null;

        // 1. 提取末尾的 "..." 或 '...' 悬停说明（从后向前寻找成对引号）
        if (working.length() >= 3) {
            char lastChar = working.charAt(working.length() - 1);
            if (lastChar == '"' || lastChar == '\'') {
                int openQuote = findOpeningQuoteFromEnd(working, lastChar);
                if (openQuote > 1 && Character.isWhitespace(working.charAt(openQuote - 1))) {
                    hoverText = unescapeQuoted(working.substring(openQuote + 1, working.length() - 1), lastChar);
                    working = working.substring(0, openQuote).trim();
                }
            }
        }

        Integer reqW = null;
        Integer reqH = null;
        MarkdownBlock.Alignment alignment = MarkdownBlock.Alignment.CENTER;

        // 2. 循环剥离末尾独立的 =WxH / =W / =xH 尺寸标记或 #left/#center/#right 对齐标记
        boolean stripped = true;
        while (stripped && !working.isEmpty()) {
            stripped = false;

            Matcher alignMatcher = TRAILING_ALIGN_PATTERN.matcher(working);
            if (alignMatcher.find()) {
                alignment = parseAlignment(alignMatcher.group(1));
                working = working.substring(0, alignMatcher.start()).trim();
                stripped = true;
                continue;
            }

            int lastSpace = findLastWhitespace(working);
            if (lastSpace > 0) {
                String tail = working.substring(lastSpace + 1).trim();
                Matcher sizeMatcher = SIZE_TOKEN_PATTERN.matcher(tail);
                if (sizeMatcher.matches() && (sizeMatcher.group(1) != null || sizeMatcher.group(2) != null)) {
                    if (sizeMatcher.group(1) != null) {
                        reqW = parsePositiveDim(sizeMatcher.group(1));
                    }
                    if (sizeMatcher.group(2) != null) {
                        reqH = parsePositiveDim(sizeMatcher.group(2));
                    }
                    working = working.substring(0, lastSpace).trim();
                    stripped = true;
                }
            }
        }

        // 支持 <src> 尖括号包裹的路径（兼容含空格文件名）
        if (working.startsWith("<") && working.endsWith(">") && working.length() > 2) {
            working = working.substring(1, working.length() - 1).trim();
        }

        return new ParsedImageSpec(working, reqW, reqH, alignment, hoverText);
    }

    private static MarkdownBlock.Alignment parseAlignment(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        if ("left".equals(lower)) {
            return MarkdownBlock.Alignment.LEFT;
        }
        if ("right".equals(lower)) {
            return MarkdownBlock.Alignment.RIGHT;
        }
        return MarkdownBlock.Alignment.CENTER;
    }

    private static @Nullable Integer parsePositiveDim(String digits) {
        try {
            int v = Integer.parseInt(digits);
            return v > 0 ? Math.min(v, 1024) : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static @Nullable String unquoteTitle(String raw) {
        if (raw.length() < 2) {
            return null;
        }
        char q = raw.charAt(0);
        if ((q == '"' || q == '\'') && raw.charAt(raw.length() - 1) == q) {
            return unescapeQuoted(raw.substring(1, raw.length() - 1), q);
        }
        return null;
    }

    private static String unescapeQuoted(String inner, char quoteChar) {
        StringBuilder sb = new StringBuilder(inner.length());
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '\\' && i + 1 < inner.length()) {
                char next = inner.charAt(i + 1);
                if (next == 'n') {
                    sb.append('\n');
                    i++;
                    continue;
                }
                if (next == quoteChar || next == '\\') {
                    sb.append(next);
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static int findOpeningQuoteFromEnd(String text, char quoteChar) {
        for (int i = text.length() - 2; i >= 0; i--) {
            if (text.charAt(i) == quoteChar && !isEscaped(text, i)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isEscaped(String text, int index) {
        int slashes = 0;
        for (int i = index - 1; i >= 0 && text.charAt(i) == '\\'; i--) {
            slashes++;
        }
        return (slashes & 1) == 1;
    }

    private static int findFirstWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static int findLastWhitespace(String text) {
        for (int i = text.length() - 1; i >= 0; i--) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }
}
