package com.quest_markdown.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.markdown.FtbNativeBlockHost;
import com.quest_markdown.client.markdown.QuestMarkdownRenderHook;
import dev.ftb.mods.ftblibrary.ui.BlankPanel;
import dev.ftb.mods.ftblibrary.ui.TextField;
import dev.ftb.mods.ftblibrary.ui.Widget;
import dev.ftb.mods.ftbquests.client.gui.quests.QuestDescriptionTextField;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import dev.ftb.mods.ftbquests.client.gui.quests.embedded.BaseContentsWidget;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.translation.TranslationKey;
import dev.ftb.mods.ftbquests.util.TextUtils;
import dev.ftb.mods.ftbquests.util.component.QuestDescriptionLine;
import dev.ftb.mods.ftbquests.util.component.TextContentLine;
import net.minecraft.client.Minecraft;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

// 仅在新版 FTB Quests（>= 2101.1.40）启用：适配 QuestDescriptionLine 模型、三参数 editDescLine 与新版原生内嵌控件。
@Mixin(value = ViewQuestPanel.class, remap = false)
public abstract class ViewQuestPanelV41Mixin implements FtbNativeBlockHost {
    @Shadow
    private Quest quest;

    @Shadow
    private BlankPanel panelText;

    @Unique
    private int quest_markdown$currentDescLineIndex = -1;

    // 记录当前正在构建的描述行索引（ordinal = 0 为 pageIndices.get，ordinal = 1 为 quest.getDescription().get）
    @WrapOperation(
            method = "addDescriptionText",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/List;get(I)Ljava/lang/Object;",
                    ordinal = 1
            )
    )
    private Object quest_markdown$capture_description_line_index(List<?> list, int index, Operation<Object> original) {
        this.quest_markdown$currentDescLineIndex = index;
        return original.call(list, index);
    }

    // 拦截新版 addDescriptionText 循环中唯一一次 panelText.add(widget)（ordinal = 1；ordinal = 0 为副标题间距）
    @WrapOperation(
            method = "addDescriptionText",
            at = @At(
                    value = "INVOKE",
                    target = "Ldev/ftb/mods/ftblibrary/ui/BlankPanel;add(Ldev/ftb/mods/ftblibrary/ui/Widget;)V",
                    ordinal = 1
            )
    )
    private void quest_markdown$render_external_markdown(
            BlankPanel targetPanel,
            Widget widget,
            Operation<Void> original
    ) {
        QuestMarkdownRenderHook.handleDescriptionWidget(
                (ViewQuestPanel) (Object) this,
                this.quest,
                this.panelText,
                this.quest_markdown$currentDescLineIndex,
                targetPanel,
                widget,
                original
        );
    }

    // 拦截来自外部 .md 内嵌原生控件的误触发编辑（新版 editDescLine 为三参数签名）
    @Inject(method = "editDescLine", at = @At("HEAD"), cancellable = true)
    private void quest_markdown$guard_embedded_ftb_edit(Widget widget, int line, boolean context, CallbackInfo ci) {
        if (line <= FtbNativeBlockHost.EMBEDDED_FTB_READONLY_LINE) {
            ci.cancel();
        }
    }

    // 直接使用新版 FTB Quests 的 QuestDescriptionLine 管线渲染 ```ftb 块内条目（自动支持图片/物品/流体/富文本）
    @Override
    public void quest_markdown$appendNativeFtbEntry(String rawEntry, int availableWidth) {
        if (rawEntry == null || rawEntry.isEmpty()) {
            this.quest_markdown$addSingleReadonlyTextField(Component.empty(), availableWidth);
            return;
        }
        HolderLookup.Provider lookup = (this.quest != null && this.quest.getQuestFile() != null)
                ? this.quest.getQuestFile().holderLookup()
                : null;
        if (lookup == null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.level != null) {
                lookup = mc.level.registryAccess();
            }
        }
        try {
            QuestDescriptionLine descLine = TextUtils.parseRawText(rawEntry, lookup);
            if (descLine instanceof TextContentLine textLine && textLine.getComponent().getString().contains("\n")) {
                TextUtils.processComponentWithPossibleNewlines(
                        textLine.getComponent(),
                        part -> this.quest_markdown$addSingleReadonlyTextField(part, availableWidth)
                );
                return;
            }
            Widget widget = descLine.createWidget(
                    this.panelText,
                    this.quest,
                    QuestDescriptionLine.EditCallback.NONE,
                    false
            );
            if (widget == null) {
                return;
            }
            if (widget instanceof BaseContentsWidget<?> embedded) {
                embedded.layout(availableWidth);
            } else if (widget instanceof TextField textField) {
                textField.setMaxWidth(availableWidth);
                textField.setWidth(availableWidth);
            }
            this.panelText.add(widget);
        } catch (Throwable throwable) {
            QuestMarkdown.LOGGER.warn("Failed to render embedded FTB v41 entry: {}", throwable.getMessage());
            this.quest_markdown$addSingleReadonlyTextField(Component.literal(rawEntry), availableWidth);
        }
    }

    @Unique
    private void quest_markdown$addSingleReadonlyTextField(Component component, int availableWidth) {
        QuestDescriptionTextField field = new QuestDescriptionTextField(
                this.panelText,
                this.quest,
                TranslationKey.QUEST_DESC,
                QuestDescriptionLine.EditCallback.NONE
        );
        field.setMaxWidth(availableWidth);
        field.setSpacing(9);
        field.setText(component);
        field.setWidth(availableWidth);
        this.panelText.add(field);
    }
}
