package com.quest_markdown.client.markdown;

import com.quest_markdown.QuestMarkdown;
import dev.ftb.mods.ftblibrary.icon.Icon;
import dev.ftb.mods.ftblibrary.icon.ItemIcon;
import dev.ftb.mods.ftblibrary.ui.BaseScreen;
import dev.ftb.mods.ftblibrary.ui.Widget;
import dev.ftb.mods.ftblibrary.util.TooltipList;
import dev.ftb.mods.ftblibrary.util.client.ClientTextComponentUtils;
import dev.ftb.mods.ftbquests.FTBQuests;
import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import dev.ftb.mods.ftbquests.client.gui.quests.QuestScreen;
import dev.ftb.mods.ftbquests.quest.Chapter;
import dev.ftb.mods.ftbquests.quest.ImageClickAction;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.QuestLink;
import dev.ftb.mods.ftbquests.quest.QuestObject;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import org.jetbrains.annotations.Nullable;

import java.util.List;

// 客户端任务引用、行内物品、悬停说明、剪贴板复制、聊天预填、JEI/EMI 配方与模组文档跳转统一桥接器（1.21.1 NeoForge）
public final class QuestLinkHelper {
    private static final long COPIED_FEEDBACK_MS = 1600L;
    private static volatile @Nullable String lastCopiedPayload;
    private static volatile long lastCopiedAtMs;

    private QuestLinkHelper() {
    }

    // 根据解析出的任务目标查找当前客户端任务书对象（支持任务、章节、链接任务等）
    public static @Nullable QuestObject resolveObject(@Nullable QuestLinkTarget target) {
        if (target == null || !ClientQuestFile.exists()) {
            return null;
        }
        ClientQuestFile file = ClientQuestFile.getInstance();
        if (file == null) {
            return null;
        }
        return file.get(target.id());
    }

    // 根据物品 ID 解析已注册物品实例（未注册或空气返回 ItemStack.EMPTY）
    public static ItemStack resolveItemStack(@Nullable String rawItemId) {
        String normalized = MarkdownLinkAction.normalizeItemId(rawItemId);
        if (normalized == null) {
            return ItemStack.EMPTY;
        }
        ResourceLocation id = ResourceLocation.tryParse(normalized);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            return ItemStack.EMPTY;
        }
        Item item = BuiltInRegistries.ITEM.get(id);
        return item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item);
    }

    // 解析行内物品图标，未找到时返回 null
    public static @Nullable Icon resolveItemIcon(@Nullable String rawItemId) {
        ItemStack stack = resolveItemStack(rawItemId);
        return stack.isEmpty() ? null : ItemIcon.getItemIcon(stack);
    }

    // 按玩家当前键位设置动态解析按键名称（如 key.jump -> Space / 空格）
    public static String resolveKeybindText(@Nullable String keybindKey) {
        if (keybindKey == null || keybindKey.isBlank()) {
            return "";
        }
        String resolved = Component.keybind(keybindKey).getString();
        return (resolved == null || resolved.isBlank()) ? keybindKey : resolved;
    }

    // 动态解析自动标题链接（[[任务ID]] / [](#任务ID) / [[item:ID]]）的当前本地化显示名
    public static String resolveAutoTitle(@Nullable String linkUrl) {
        return resolveAutoTitle(linkUrl, null);
    }

    public static String resolveAutoTitle(@Nullable String linkUrl, @Nullable String itemId) {
        if (itemId != null) {
            ItemStack stack = resolveItemStack(itemId);
            if (!stack.isEmpty()) {
                String name = stack.getHoverName().getString();
                if (name != null && !name.isBlank()) {
                    return name;
                }
            }
            return "#" + itemId;
        }
        MarkdownLinkAction.ParsedAction action = MarkdownLinkAction.parse(linkUrl);
        if (action == null) {
            return linkUrl == null ? "" : linkUrl;
        }
        if (action.kind() == MarkdownLinkAction.Kind.ITEM || action.kind() == MarkdownLinkAction.Kind.RECIPE) {
            return resolveAutoTitle(null, action.payload());
        }
        if (action.kind() == MarkdownLinkAction.Kind.QUEST && action.questTarget() != null) {
            QuestObject object = resolveObject(action.questTarget());
            if (object != null) {
                String title = object.getTitle().getString();
                if (title != null && !title.isBlank()) {
                    return title;
                }
            }
            return "#" + action.questTarget().hexId();
        }
        return linkUrl == null ? "" : linkUrl;
    }

    // 判断链接或行内物品是否指向失效目标（用于渲染阶段给作者直观的红色提示）
    public static boolean isMissingTarget(@Nullable String linkUrl) {
        return isMissingTarget(linkUrl, null);
    }

    public static boolean isMissingTarget(@Nullable String linkUrl, @Nullable String itemId) {
        if (itemId != null) {
            return resolveItemStack(itemId).isEmpty();
        }
        MarkdownLinkAction.ParsedAction action = MarkdownLinkAction.parse(linkUrl);
        if (action == null) {
            return false;
        }
        if (action.kind() == MarkdownLinkAction.Kind.QUEST) {
            return resolveObject(action.questTarget()) == null;
        }
        if (action.kind() == MarkdownLinkAction.Kind.ITEM || action.kind() == MarkdownLinkAction.Kind.RECIPE) {
            return resolveItemStack(action.payload()).isEmpty();
        }
        return false;
    }

    // 判断是否为纯悬停提示链接（视觉上使用柔和青色而非外链蓝）
    public static boolean isHoverOnlyLink(@Nullable String linkUrl) {
        MarkdownLinkAction.ParsedAction action = MarkdownLinkAction.parse(linkUrl);
        return action != null && action.kind() == MarkdownLinkAction.Kind.HOVER_ONLY;
    }

    // 为任务引用、行内物品、各类 FTB 动作或普通超链接追加悬停提示
    public static void appendLinkTooltip(String url, TooltipList list) {
        appendLinkTooltip(url, null, null, list);
    }

    public static void appendLinkTooltip(@Nullable String url, @Nullable String hoverText, @Nullable String itemId, TooltipList list) {
        MarkdownLinkAction.ParsedAction action = MarkdownLinkAction.parse(url);

        // 纯悬停提示（hover: 或 # "提示"）
        if (action != null && action.kind() == MarkdownLinkAction.Kind.HOVER_ONLY) {
            String tip = (hoverText != null && !hoverText.isEmpty()) ? hoverText : action.payload();
            appendFormattedHoverLines(tip, list);
            return;
        }

        // 仅当未指定外层非物品动作（如 quest:/copy:/command:）时，才按物品/配方展示真实 ItemStack 悬停提示
        boolean isItemOrRecipeAction = action == null
                || action.kind() == MarkdownLinkAction.Kind.ITEM
                || action.kind() == MarkdownLinkAction.Kind.RECIPE;
        String effectiveItemId = isItemOrRecipeAction ? itemId : null;
        if (effectiveItemId == null && action != null
                && (action.kind() == MarkdownLinkAction.Kind.ITEM || action.kind() == MarkdownLinkAction.Kind.RECIPE)) {
            effectiveItemId = action.payload();
        }
        if (effectiveItemId != null) {
            ItemStack stack = resolveItemStack(effectiveItemId);
            if (stack.isEmpty()) {
                list.add(Component.translatable("quest_markdown.item_link.missing", effectiveItemId)
                        .withStyle(ChatFormatting.RED));
                return;
            }
            appendItemStackTooltip(stack, list);
            if (hoverText != null && !hoverText.isEmpty()) {
                appendFormattedHoverLines(hoverText, list);
            }
            if (FTBQuests.getRecipeModHelper().isRecipeModAvailable()) {
                list.add(Component.translatable("quest_markdown.link.recipe_hint")
                        .withStyle(ChatFormatting.DARK_GRAY));
            }
            return;
        }

        if (action == null) {
            if (hoverText != null && !hoverText.isEmpty()) {
                appendFormattedHoverLines(hoverText, list);
            }
            return;
        }

        switch (action.kind()) {
            case QUEST -> {
                QuestLinkTarget target = action.questTarget();
                QuestObject object = resolveObject(target);
                if (object == null) {
                    list.add(Component.translatable("quest_markdown.quest_link.missing", target.hexId())
                            .withStyle(ChatFormatting.RED));
                } else {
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
                if (hoverText != null && !hoverText.isEmpty()) {
                    appendFormattedHoverLines(hoverText, list);
                }
            }
            case COPY -> {
                boolean recentlyCopied = action.payload().equals(lastCopiedPayload)
                        && (System.currentTimeMillis() - lastCopiedAtMs) <= COPIED_FEEDBACK_MS;
                if (recentlyCopied) {
                    list.add(Component.translatable("quest_markdown.link.copied")
                            .withStyle(ChatFormatting.GREEN));
                } else {
                    list.add(Component.translatable("quest_markdown.link.copy", truncatePreview(action.payload(), 64))
                            .withStyle(ChatFormatting.AQUA));
                }
                if (hoverText != null && !hoverText.isEmpty()) {
                    appendFormattedHoverLines(hoverText, list);
                }
            }
            case SUGGEST -> {
                list.add(Component.translatable("quest_markdown.link.suggest", truncatePreview(action.payload(), 64))
                        .withStyle(ChatFormatting.AQUA));
                if (hoverText != null && !hoverText.isEmpty()) {
                    appendFormattedHoverLines(hoverText, list);
                }
            }
            case COMMAND -> {
                list.add(Component.translatable("quest_markdown.link.command", truncatePreview(action.payload(), 64))
                        .withStyle(ChatFormatting.GOLD));
                if (hoverText != null && !hoverText.isEmpty()) {
                    appendFormattedHoverLines(hoverText, list);
                }
            }
            case DOCS -> {
                list.add(Component.translatable("quest_markdown.link.docs", action.payload())
                        .withStyle(ChatFormatting.AQUA));
                if (hoverText != null && !hoverText.isEmpty()) {
                    appendFormattedHoverLines(hoverText, list);
                }
            }
            default -> {
                if (hoverText != null && !hoverText.isEmpty()) {
                    appendFormattedHoverLines(hoverText, list);
                    list.add(Component.literal(url).withStyle(ChatFormatting.DARK_GRAY));
                } else if (url != null) {
                    list.string(url);
                }
            }
        }
    }

    // 处理 Markdown 链接点击：支持任务/页码跳转、剪贴板复制、聊天预填、JEI/EMI 配方、模组文档与 FTB 原生 handleClick
    public static boolean handleLinkClick(Widget widget, String url) {
        return handleLinkClick(widget, url, null);
    }

    public static boolean handleLinkClick(Widget widget, @Nullable String url, @Nullable String itemId) {
        MarkdownLinkAction.ParsedAction action = MarkdownLinkAction.parse(url);
        if (action == null) {
            if (itemId != null) {
                return openItemRecipes(widget, itemId);
            }
            return false;
        }

        return switch (action.kind()) {
            case HOVER_ONLY -> true;
            case QUEST -> handleQuestJump(widget, action.questTarget(), url);
            case ITEM, RECIPE -> openItemRecipes(widget, itemId != null ? itemId : action.payload());
            case COPY -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.keyboardHandler != null) {
                    mc.keyboardHandler.setClipboard(action.payload());
                    lastCopiedPayload = action.payload();
                    lastCopiedAtMs = System.currentTimeMillis();
                    widget.playClickSound();
                }
                yield true;
            }
            case SUGGEST -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null) {
                    widget.playClickSound();
                    mc.setScreen(new ChatScreen(action.payload()));
                }
                yield true;
            }
            case DOCS -> {
                try {
                    new ImageClickAction(ImageClickAction.ActionType.SHOW_DOCS, action.payload()).run();
                    widget.playClickSound();
                } catch (Throwable throwable) {
                    QuestMarkdown.LOGGER.warn("Failed to open docs link '{}': {}", action.payload(), throwable.getMessage());
                }
                yield true;
            }
            default -> widget.handleClick(url);
        };
    }

    private static boolean handleQuestJump(Widget widget, @Nullable QuestLinkTarget target, @Nullable String rawUrl) {
        QuestObject object = resolveObject(target);
        if (object == null) {
            QuestMarkdown.LOGGER.debug("Markdown quest link target not found: {}", rawUrl);
            return true;
        }
        BaseScreen gui = widget.getGui();
        if (!(gui instanceof QuestScreen questScreen)) {
            return rawUrl != null && widget.handleClick(rawUrl);
        }

        Quest targetQuest = resolveTargetQuest(object);
        boolean sameViewedQuest = targetQuest != null && questScreen.viewQuestPanel.getViewedQuest() == targetQuest;
        if (targetQuest != null && target != null && target.page() > 0) {
            questScreen.viewQuestPanel.setCurrentPage(targetQuest.id, Math.max(0, target.page() - 1));
        }
        questScreen.open(object, true);
        if (sameViewedQuest && target != null && target.page() > 0) {
            questScreen.refreshViewQuestPanel();
        }
        widget.playClickSound();
        return true;
    }

    private static boolean openItemRecipes(Widget widget, String itemId) {
        ItemStack stack = resolveItemStack(itemId);
        if (stack.isEmpty()) {
            QuestMarkdown.LOGGER.debug("Markdown item/recipe target not found: {}", itemId);
            return true;
        }
        if (FTBQuests.getRecipeModHelper().isRecipeModAvailable()) {
            FTBQuests.getRecipeModHelper().showRecipes(stack);
            widget.playClickSound();
        }
        return true;
    }

    private static void appendItemStackTooltip(ItemStack stack, TooltipList list) {
        Minecraft mc = Minecraft.getInstance();
        TooltipFlag flag = (mc != null && mc.options.advancedItemTooltips)
                ? TooltipFlag.Default.ADVANCED
                : TooltipFlag.Default.NORMAL;
        List<Component> lines = stack.getTooltipLines(
                Item.TooltipContext.of(mc != null ? mc.level : null),
                mc != null ? mc.player : null,
                flag
        );
        for (Component line : lines) {
            list.add(line);
        }
    }

    private static void appendFormattedHoverLines(@Nullable String rawHover, TooltipList list) {
        if (rawHover == null || rawHover.isEmpty()) {
            return;
        }
        String normalized = rawHover.replace("\\n", "\n");
        for (String line : normalized.split("\n", -1)) {
            try {
                list.add(ClientTextComponentUtils.parse(line));
            } catch (Throwable ignored) {
                list.add(Component.literal(line).withStyle(ChatFormatting.GRAY));
            }
        }
    }

    private static String truncatePreview(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars - 1) + "…";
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
