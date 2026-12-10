package com.quest_markdown.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.MarkdownEditorActions;
import com.quest_markdown.client.markdown.QuestAutoWidthHelper;
import dev.ftb.mods.ftblibrary.ui.BaseScreen;
import dev.ftb.mods.ftblibrary.ui.ContextMenu;
import dev.ftb.mods.ftblibrary.ui.ContextMenuItem;
import dev.ftb.mods.ftblibrary.ui.ModalPanel;
import dev.ftb.mods.ftblibrary.ui.Panel;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import dev.ftb.mods.ftbquests.quest.Quest;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

// 新旧 FTB Quests 共用的 ViewQuestPanel Mixin：自动窗口宽度、耗时日志与编辑菜单插入入口。
@Mixin(value = ViewQuestPanel.class, remap = false)
public abstract class ViewQuestPanelMixin extends ModalPanel {
    @Shadow
    private Quest quest;

    @Unique
    private long quest_markdown$addWidgetsStartNs = 0L;

    @Shadow
    private int getCurrentPage() {
        throw new AssertionError();
    }

    @Shadow
    private void appendToPage(List<String> list, List<String> toAdd, int pageNumber) {
        throw new AssertionError();
    }

    protected ViewQuestPanelMixin(Panel panel) {
        super(panel);
    }

    // 在计算窗口宽度前预取 Markdown 文档，并在编辑模式下按规则自动写入一次推荐的 min_width
    @Inject(method = "addWidgets", at = @At("HEAD"))
    private void quest_markdown$prepare_auto_window_width(CallbackInfo ci) {
        this.quest_markdown$addWidgetsStartNs = System.nanoTime();
        if (this.quest == null) {
            return;
        }
        boolean canEdit = this.quest.getQuestFile() != null && this.quest.getQuestFile().canEdit();
        QuestAutoWidthHelper.prepareAndApplyAutoWidth(this.quest, (ViewQuestPanel) (Object) this, canEdit);
    }

    @Inject(method = "addWidgets", at = @At("TAIL"))
    private void quest_markdown$log_add_widgets_timing(CallbackInfo ci) {
        if (this.quest == null || this.quest_markdown$addWidgetsStartNs <= 0L) {
            return;
        }
        double elapsedMs = (System.nanoTime() - this.quest_markdown$addWidgetsStartNs) / 1_000_000.0D;
        this.quest_markdown$addWidgetsStartNs = 0L;
        if (elapsedMs >= 10.0D) {
            QuestMarkdown.LOGGER.info(
                    "ViewQuestPanel.addWidgets for quest {} took {} ms",
                    this.quest.getCodeString(),
                    String.format(Locale.ROOT, "%.2f", elapsedMs)
            );
        } else {
            QuestMarkdown.LOGGER.debug(
                    "ViewQuestPanel.addWidgets for quest {} took {} ms",
                    this.quest.getCodeString(),
                    String.format(Locale.ROOT, "%.2f", elapsedMs)
            );
        }
    }

    // 当任务未显式设置 min_width（为 0）时使用文档推荐宽度兜底；并对引用 Markdown 的任务限制不超过当前屏幕可用宽度
    @WrapOperation(
            method = "addWidgets",
            at = @At(
                    value = "INVOKE",
                    target = "Ldev/ftb/mods/ftbquests/quest/Quest;getMinWidth()I"
            )
    )
    private int quest_markdown$fallback_auto_min_width(Quest targetQuest, Operation<Integer> original) {
        int configured = original.call(targetQuest);
        int effective = configured > 0
                ? configured
                : QuestAutoWidthHelper.resolveRuntimeFallbackWidth(targetQuest, (ViewQuestPanel) (Object) this);
        if (effective > 0 && !QuestAutoWidthHelper.extractReferencedDocs(targetQuest).isEmpty()) {
            int guiWidth = this.getGui() != null ? this.getGui().width : 0;
            if (guiWidth > 240) {
                effective = Math.min(effective, guiWidth - 40);
            }
        }
        return effective;
    }

    // 在编辑按钮右键菜单中追加“插入 Markdown 文档”入口
    @WrapOperation(
            method = "openEditButtonContextMenu",
            at = @At(
                    value = "INVOKE",
                    target = "Ldev/ftb/mods/ftblibrary/ui/BaseScreen;openContextMenu(Ljava/util/List;)Ldev/ftb/mods/ftblibrary/ui/ContextMenu;"
            )
    )
    private ContextMenu quest_markdown$add_insert_markdown_menu(
            BaseScreen screen,
            List<ContextMenuItem> menuItems,
            Operation<ContextMenu> original
    ) {
        MarkdownEditorActions.addInsertMenuItem((ViewQuestPanel) (Object) this, menuItems, this::quest_markdown$appendMarkdownTag);
        return original.call(screen, menuItems);
    }

    @Unique
    private void quest_markdown$appendMarkdownTag(String tagLine) {
        if (this.quest == null) {
            return;
        }
        List<String> description = new ArrayList<>(this.quest.getRawDescription());
        this.appendToPage(description, List.of(tagLine), this.getCurrentPage());
        this.quest.setRawDescription(List.copyOf(description));
        MarkdownEditorActions.syncEditedQuest(this.quest);
        this.refreshWidgets();
    }
}
