package com.quest_markdown.client.markdown;

// ViewQuestPanel Mixin 暴露给 Markdown 渲染器的原生 FTB 任务描述控件桥接接口
public interface FtbNativeBlockHost {
    // 嵌入于 .md 内的原生控件使用负哨兵行号，防止编辑模式下误触发 editDescLine 覆写外部文档引用行
    int EMBEDDED_FTB_READONLY_LINE = -100;

    void quest_markdown$appendNativeFtbEntry(String rawEntry, int availableWidth);

    // 设置指定任务在详情面板中的当前页码（0 起始），供 1.20.1 跨任务带页码跳转复用
    void quest_markdown$setQuestPage(long questId, int pageIndex);
}
