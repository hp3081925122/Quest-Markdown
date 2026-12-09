package com.quest_markdown.client.markdown;

import com.quest_markdown.QuestMarkdown;
import dev.ftb.mods.ftblibrary.ui.BaseScreen;
import dev.ftb.mods.ftblibrary.ui.Widget;
import dev.ftb.mods.ftblibrary.util.TooltipList;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.client.gui.quests.QuestScreen;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.QuestLink;
import dev.ftb.mods.ftbquests.quest.QuestObject;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

// 客户端任务引用解析、动态标题填充、悬停提示与点击跳转桥接器（1.20.1 Forge）
public final class QuestLinkHelper {
    private QuestLinkHelper() {
    }

    // 根据解析出的任务目标查找当前客户端任务书对象（支持任务、章节、链接任务等）
    public static @Nullable QuestObject resolveObject(@Nullable QuestLinkTarget target) {
        if (target == null || !ClientQuestFile.exists()) {
            return null;
        }
        ClientQuestFile file = ClientQuestFile.INSTANCE;
        if (file == null) {
            return null;
        }
        return file.get(target.id());
    }

    // 动态解析自动标题链接（[[任务ID]] / [](#任务ID)）的当前本地化显示名
    public static String resolveAutoTitle(@Nullable String linkUrl) {
        QuestLinkTarget target = QuestLinkTarget.parseLinkUrl(linkUrl);
        if (target == null) {
            return linkUrl == null ? "" : linkUrl;
        }
        QuestObject object = resolveObject(target);
        if (object != null) {
            String title = object.getTitle().getString();
            if (title != null && !title.isBlank()) {
                return title;
            }
        }
        return "#" + target.hexId();
    }

    // 判断链接是否为失效的任务引用（用于渲染阶段给作者直观的颜色提示）
    public static boolean isMissingTarget(@Nullable String linkUrl) {
        QuestLinkTarget target = QuestLinkTarget.parseLinkUrl(linkUrl);
        return target != null && resolveObject(target) == null;
    }

    // 为任务引用或普通超链接追加悬停提示：任务引用展示目标标题、页码与所属章节
    public static void appendLinkTooltip(String url, TooltipList list) {
        QuestLinkTarget target = QuestLinkTarget.parseLinkUrl(url);
        if (target == null) {
            list.string(url);
            return;
        }

        QuestObject object = resolveObject(target);
        if (object == null) {
            list.add(Component.translatable("quest_markdown.quest_link.missing", target.hexId())
                    .withStyle(ChatFormatting.RED));
            return;
        }

        if (target.page() > 0) {
            list.add(Component.translatable("quest_markdown.quest_link.jump_page", object.getTitle(), target.page())
                    .withStyle(ChatFormatting.AQUA));
        } else {
            list.add(Component.translatable("quest_markdown.quest_link.jump", object.getTitle())
                    .withStyle(ChatFormatting.AQUA));
        }

        Chapter chapter = resolveChapter(object);
        if (chapter != null) {
            list.add(chapter.getTitle().copy().withStyle(ChatFormatting.GRAY));
        }
    }

    // 处理 Markdown 链接点击：任务引用执行任务/章节与指定页码跳转，其余 URL 回退 FTB 原生 handleClick
    public static boolean handleLinkClick(Widget widget, String url) {
        QuestLinkTarget target = QuestLinkTarget.parseLinkUrl(url);
        if (target == null) {
            return widget.handleClick(url);
        }

        QuestObject object = resolveObject(target);
        if (object == null) {
            QuestMarkdown.LOGGER.debug("Markdown quest link target not found: {}", url);
            return true;
        }

        BaseScreen gui = widget.getGui();
        if (!(gui instanceof QuestScreen questScreen)) {
            return widget.handleClick(url);
        }

        Quest targetQuest = resolveTargetQuest(object);
        boolean sameViewedQuest = targetQuest != null && questScreen.viewQuestPanel.getViewedQuest() == targetQuest;
        if (targetQuest != null && target.page() > 0
                && (Object) questScreen.viewQuestPanel instanceof FtbNativeBlockHost host) {
            host.quest_markdown$setQuestPage(targetQuest.id, Math.max(0, target.page() - 1));
        }
        questScreen.open(object, true);
        if (sameViewedQuest && target.page() > 0) {
            questScreen.refreshViewQuestPanel();
        }
        widget.playClickSound();
        return true;
    }

    private static @Nullable Quest resolveTargetQuest(QuestObject object) {
        if (object instanceof Quest quest) {
            return quest;
        }
        if (object instanceof QuestLink link) {
            return link.getQuest().orElse(null);
        }
        return null;
    }

    private static @Nullable Chapter resolveChapter(QuestObject object) {
        if (object instanceof Quest quest) {
            return quest.getChapter();
        }
        if (object instanceof QuestLink link) {
            return link.getChapter();
        }
        return null;
    }
}
