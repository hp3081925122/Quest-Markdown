package com.quest_markdown.client.markdown;

// ViewQuestPanel Mixin 暴露给 Markdown 渲染器的原生 FTB 任务描述控件桥接接口
public interface FtbNativeBlockHost {
    // 嵌入于 .md 内的原生控件使用负哨兵行号，防止编辑模式下误触发 editDescLine 覆写外部文档引用行
    int EMBEDDED_FTB_READONLY_LINE = -100;

    void quest_markdown$appendNativeFtbEntry(String rawEntry, int availableWidth);
}
