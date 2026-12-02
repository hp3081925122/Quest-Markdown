package com.quest_markdown.doc;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 解析并校验任务描述中的 Markdown 文档引用标记，例如 {quest_markdown:guide/intro.md} 或 {md:example.md}
public final class MarkdownDocumentReference {
    // 兼容原始文本 {quest_markdown:...} 与被 FTB Library 当作翻译键剥离花括号后的 quest_markdown:...
    private static final Pattern TAG_PATTERN = Pattern.compile("^\\s*\\{?(?:quest_markdown|md):([^}]+?)\\}?\\s*$");

    private MarkdownDocumentReference() {
    }

    public static Optional<String> parse(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = TAG_PATTERN.matcher(rawText);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        return sanitizeRelativePath(matcher.group(1));
    }

    public static String formatTag(String relativePath) {
        return "{quest_markdown:" + relativePath + "}";
    }

    // 规范化相对路径，拦截路径穿越、绝对路径和非法后缀
    public static Optional<String> sanitizeRelativePath(String input) {
        if (input == null) {
            return Optional.empty();
        }
        String normalized = input.trim().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isEmpty() || normalized.contains(":") || normalized.contains("\0")) {
            return Optional.empty();
        }
        String[] segments = normalized.split("/");
        StringBuilder builder = new StringBuilder();
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return Optional.empty();
            }
            if (!builder.isEmpty()) {
                builder.append('/');
            }
            builder.append(segment);
        }
        String result = builder.toString();
        String lower = result.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".md") && !lower.endsWith(".markdown")) {
            result = result + ".md";
        }
        return Optional.of(result);
    }
}
