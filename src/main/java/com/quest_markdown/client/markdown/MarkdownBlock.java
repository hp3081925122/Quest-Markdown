package com.quest_markdown.client.markdown;

import org.jetbrains.annotations.Nullable;

import java.util.List;

// Markdown 块级与行内结构化语法树节点定义（含 LaTeX 数学公式、Mermaid 流程图、Callout 提示框、复选框与 FTB 交互元素）
public sealed interface MarkdownBlock permits
        MarkdownBlock.Heading,
        MarkdownBlock.Paragraph,
        MarkdownBlock.Blockquote,
        MarkdownBlock.ListItem,
        MarkdownBlock.CodeBlock,
        MarkdownBlock.MathBlock,
        MarkdownBlock.MermaidBlock,
        MarkdownBlock.HorizontalRule,
        MarkdownBlock.ImageBlock,
        MarkdownBlock.TableBlock,
        MarkdownBlock.FtbNativeBlock {

    enum Alignment {
        LEFT,
        CENTER,
        RIGHT
    }

    // GitHub / Obsidian 风格 Callout 提示卡片类型
    enum CalloutType {
        NONE,
        NOTE,
        TIP,
        IMPORTANT,
        WARNING,
        CAUTION
    }

    // 任务清单复选框状态（- [ ] / - [x]）
    enum CheckState {
        NONE,
        UNCHECKED,
        CHECKED
    }

    // 行内富文本片段，保留样式、代码胶囊、数学公式、超链接、自定义悬停提示、行内物品图标与按键胶囊元信息
    record InlineRun(
            String text,
            boolean bold,
            boolean italic,
            boolean strikethrough,
            boolean underlined,
            boolean code,
            boolean math,
            @Nullable Integer color,
            @Nullable String linkUrl,
            @Nullable String hoverText,
            @Nullable String itemId,
            boolean autoLabel,
            boolean keycap,
            @Nullable String keybindKey
    ) {
        // 兼容旧 9 参数调用入口（普通富文本与原生公式解析器共用）
        public InlineRun(
                String text,
                boolean bold,
                boolean italic,
                boolean strikethrough,
                boolean underlined,
                boolean code,
                boolean math,
                @Nullable Integer color,
                @Nullable String linkUrl
        ) {
            this(text, bold, italic, strikethrough, underlined, code, math, color, linkUrl, null, null, false, false, null);
        }

        public boolean isLineBreak() {
            return "\n".equals(text);
        }

        public static InlineRun lineBreak() {
            return new InlineRun("\n", false, false, false, false, false, false, null, null);
        }
    }

    record Heading(int level, List<InlineRun> runs) implements MarkdownBlock {
    }

    record Paragraph(List<InlineRun> runs) implements MarkdownBlock {
    }

    record Blockquote(
            List<List<InlineRun>> lines,
            CalloutType calloutType,
            @Nullable String calloutTitle
    ) implements MarkdownBlock {
        public Blockquote(List<List<InlineRun>> lines) {
            this(lines, CalloutType.NONE, null);
        }
    }

    record ListItem(
            int indentLevel,
            String marker,
            List<InlineRun> runs,
            CheckState checkState
    ) implements MarkdownBlock {
        public ListItem(int indentLevel, String marker, List<InlineRun> runs) {
            this(indentLevel, marker, runs, CheckState.NONE);
        }
    }

    record CodeBlock(String language, List<String> lines) implements MarkdownBlock {
    }

    record MathBlock(String latex) implements MarkdownBlock {
    }

    record MermaidBlock(List<String> lines) implements MarkdownBlock {
    }

    record HorizontalRule() implements MarkdownBlock {
    }

    record ImageBlock(
            String alt,
            String source,
            @Nullable Integer requestedWidth,
            @Nullable Integer requestedHeight,
            Alignment alignment,
            @Nullable String linkUrl,
            @Nullable String hoverText
    ) implements MarkdownBlock {
        public ImageBlock(String alt, String source) {
            this(alt, source, null, null, Alignment.CENTER, null, null);
        }
    }

    record TableBlock(
            List<List<InlineRun>> headers,
            List<Alignment> alignments,
            List<List<List<InlineRun>>> rows
    ) implements MarkdownBlock {
    }

    // 嵌入于 Markdown 中的原生 FTB Quests 描述围栏块（```ftb / ```ftbq）
    record FtbNativeBlock(List<String> entries) implements MarkdownBlock {
    }
}
