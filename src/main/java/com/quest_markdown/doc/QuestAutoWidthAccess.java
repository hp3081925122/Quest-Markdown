package com.quest_markdown.doc;

// 用于访问与记录 FTB Quests 任务节点的自动窗口宽度状态，防止重复覆盖作者手动配置
public interface QuestAutoWidthAccess {
    void quest_markdown$setMinWidth(int minWidth);

    int quest_markdown$getAutoWidth();

    void quest_markdown$setAutoWidth(int width);

    String quest_markdown$getAutoDocs();

    void quest_markdown$setAutoDocs(String docsSignature);
}
