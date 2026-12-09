package com.quest_markdown.client.markdown;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

// 纯 Java 任务引用目标解析器（无 Minecraft/FTB 依赖，便于后台线程解析与单元测试）
// 支持以下格式：
// - Markdown 链接目标：#55C9E55BF95DA6E8、#55C9E55BF95DA6E8/2、quest:55C9E55BF95DA6E8/2、ftbq:55C9E55BF95DA6E8
// - Wiki 简写目标：[[55C9E55BF95DA6E8]]、[[55C9E55BF95DA6E8/2]]、[[#55C9E55BF95DA6E8]]、[[55C9E55BF95DA6E8|自定义显示名]]
public record QuestLinkTarget(long id, String hexId, int page) {
    private static final int MIN_BARE_WIKI_HEX_LENGTH = 8;
    private static final int MAX_HEX_LENGTH = 16;

    // 规范化为统一的任务链接标识（#HEX 或 #HEX/页码）
    public String toCanonicalUrl() {
        return page > 0 ? "#" + hexId + "/" + page : "#" + hexId;
    }

    // 解析标准 Markdown 链接中的任务跳转目标（要求显式 #、quest: 或 ftbq: 前缀，避免误匹配普通网页链接或锚点）
    public static @Nullable QuestLinkTarget parseLinkUrl(@Nullable String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        String body;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("#")) {
            body = trimmed.substring(1).trim();
        } else if (lower.startsWith("quest:")) {
            body = trimmed.substring(6).trim();
            if (body.startsWith("#")) {
                body = body.substring(1).trim();
            }
        } else if (lower.startsWith("ftbq:")) {
            body = trimmed.substring(5).trim();
            if (body.startsWith("#")) {
                body = body.substring(1).trim();
            }
        } else {
            return null;
        }

        return parseHexAndPage(body, 1);
    }

    // 解析 Wiki 简写 [[...]] 中的任务目标（带前缀允许 1..16 位十六进制；裸 ID 要求 8..16 位十六进制以防误匹配普通双括号文本）
    public static @Nullable QuestLinkTarget parseWikiTarget(@Nullable String rawTarget) {
        if (rawTarget == null) {
            return null;
        }
        String trimmed = rawTarget.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        QuestLinkTarget prefixed = parseLinkUrl(trimmed);
        if (prefixed != null) {
            return prefixed;
        }
        return parseHexAndPage(trimmed, MIN_BARE_WIKI_HEX_LENGTH);
    }

    // 解析 "<hexId>" 或 "<hexId>/<1-based page>"
    private static @Nullable QuestLinkTarget parseHexAndPage(String body, int minHexLength) {
        if (body.isEmpty()) {
            return null;
        }

        String hexPart;
        int page = 0;
        int slash = body.indexOf('/');
        if (slash >= 0) {
            // 仅允许单个斜杠后跟正整数页码，避免匹配相对路径
            if (body.indexOf('/', slash + 1) >= 0) {
                return null;
            }
            hexPart = body.substring(0, slash).trim();
            String pagePart = body.substring(slash + 1).trim();
            if (pagePart.isEmpty() || pagePart.length() > 6) {
                return null;
            }
            for (int i = 0; i < pagePart.length(); i++) {
                char c = pagePart.charAt(i);
                if (c < '0' || c > '9') {
                    return null;
                }
            }
            try {
                page = Integer.parseInt(pagePart);
            } catch (NumberFormatException ignored) {
                return null;
            }
            if (page <= 0) {
                return null;
            }
        } else {
            hexPart = body;
        }

        int len = hexPart.length();
        if (len < minHexLength || len > MAX_HEX_LENGTH) {
            return null;
        }
        for (int i = 0; i < len; i++) {
            char c = hexPart.charAt(i);
            boolean isHex = (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F');
            if (!isHex) {
                return null;
            }
        }

        long id;
        try {
            id = Long.parseUnsignedLong(hexPart, 16);
        } catch (NumberFormatException ignored) {
            return null;
        }
        if (id == 0L) {
            return null;
        }
        return new QuestLinkTarget(id, hexPart.toUpperCase(Locale.ROOT), page);
    }
}
