package com.quest_markdown.client.markdown;

import org.jetbrains.annotations.Nullable;

import java.util.List;

// Markdown 块级与行内结构化语法树节点定义（含 LaTeX 数学公式与 Mermaid 流程图）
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

    // 行内富文本片段，保留独立样式、行内代码、行内数学公式与超链接元信息
    record InlineRun(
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

    record Blockquote(List<List<InlineRun>> lines) implements MarkdownBlock {
    }

    record ListItem(int indentLevel, String marker, List<InlineRun> runs) implements MarkdownBlock {
    }

    record CodeBlock(String language, List<String> lines) implements MarkdownBlock {
    }

    record MathBlock(String latex) implements MarkdownBlock {
    }

    record MermaidBlock(List<String> lines) implements MarkdownBlock {
    }

    record HorizontalRule() implements MarkdownBlock {
    }

    record ImageBlock(String alt, String source) implements MarkdownBlock {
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
