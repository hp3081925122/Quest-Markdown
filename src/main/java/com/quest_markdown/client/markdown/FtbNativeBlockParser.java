package com.quest_markdown.client.markdown;

import com.quest_markdown.QuestMarkdown;
import dev.ftb.mods.ftbquests.util.TextUtils;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// 解析 Markdown 中的 ```ftb / ```ftbq 原生 FTB Quests 描述围栏块（1.20.1 Forge 版）
public final class FtbNativeBlockParser {
    private FtbNativeBlockParser() {
    }

    public static boolean isFtbBlockLanguage(@Nullable String language) {
        if (language == null || language.isBlank()) {
            return false;
        }
        String norm = language.trim().toLowerCase(Locale.ROOT);
        return "ftb".equals(norm) || "ftbq".equals(norm) || "ftbquests".equals(norm);
    }

    // 将围栏块内的文本拆分为逐条 FTB 原始描述条目；单行条目原样保留，未闭合的 JSON 对象/数组自动向后合并至闭合
    public static List<String> splitEntries(List<String> rawLines) {
        if (rawLines == null || rawLines.isEmpty()) {
            return List.of();
        }
        List<String> entries = new ArrayList<>(rawLines.size());
        int i = 0;
        while (i < rawLines.size()) {
            String line = rawLines.get(i);
            String trimmed = line == null ? "" : line.trim();
            if (trimmed.isEmpty()) {
                entries.add("");
                i++;
                continue;
            }

            char first = trimmed.charAt(0);
            if (first == '{' || first == '[') {
                int depth = updateBracketDepth(trimmed, 0);
                if (depth > 0) {
                    StringBuilder merged = new StringBuilder(trimmed);
                    int j = i + 1;
                    while (j < rawLines.size() && depth > 0) {
                        String next = rawLines.get(j);
                        String nextTrimmed = next == null ? "" : next.trim();
                        if (!nextTrimmed.isEmpty()) {
                            merged.append(' ').append(nextTrimmed);
                            depth = updateBracketDepth(nextTrimmed, depth);
                        }
                        j++;
                    }
                    if (depth == 0) {
                        entries.add(merged.toString());
                        i = j;
                        continue;
                    }
                }
            }

            entries.add(line);
            i++;
        }
        return entries;
    }

    // 按 1.20.1 FTB Quests 原生管线解析单条描述（支持 Raw JSON、{image:...}、{text:...}、翻译键与 & 颜色码）
    public static Component parseRawEntry(String rawEntry) {
        if (rawEntry == null || rawEntry.isEmpty()) {
            return Component.empty();
        }
        try {
            return TextUtils.parseRawText(rawEntry);
        } catch (Throwable throwable) {
            QuestMarkdown.LOGGER.warn("Failed to parse embedded FTB entry: {}", throwable.getMessage());
            return Component.literal(rawEntry);
        }
    }

    private static int updateBracketDepth(String line, int initialDepth) {
        int depth = initialDepth;
        boolean inString = false;
        boolean escaped = false;
        for (int idx = 0; idx < line.length(); idx++) {
            char c = line.charAt(idx);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
            }
        }
        return depth;
    }
}
