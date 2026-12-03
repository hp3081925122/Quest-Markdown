package com.quest_markdown.client.markdown;

import com.quest_markdown.QuestMarkdown;
import dev.ftb.mods.ftbquests.util.TextUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// 解析 Markdown 中的 ```ftb / ```ftbq 原生 FTB Quests 描述围栏块：
// 默认一行对应 FTB 任务描述中的一条，同时自动合并跨行格式化的 JSON 对象/数组，直接交给 FTB 原生解析器处理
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
                    // 检测到多行格式化 JSON，向后拼接直至括号配平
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

    // 按 FTB Quests 原生管线解析单条描述（支持 Raw JSON Text Component、{image:...}、{text:...}、翻译键与 & 颜色码）
    public static Component parseRawEntry(String rawEntry, @Nullable HolderLookup.Provider lookup) {
        if (rawEntry == null || rawEntry.isEmpty()) {
            return Component.empty();
        }
        HolderLookup.Provider effectiveLookup = lookup;
        if (effectiveLookup == null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.level != null) {
                effectiveLookup = mc.level.registryAccess();
            }
        }
        try {
            return TextUtils.parseRawText(rawEntry, effectiveLookup);
        } catch (Throwable throwable) {
            QuestMarkdown.LOGGER.warn("Failed to parse embedded FTB entry: {}", throwable.getMessage());
            return Component.literal(rawEntry);
        }
    }

    // 统计一行文本对 JSON 大括号/中括号嵌套深度的净变化，正确忽略字符串字面量与转义引号内的括号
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
