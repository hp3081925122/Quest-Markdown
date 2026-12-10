package com.quest_markdown.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.markdown.FtbNativeBlockHost;
import com.quest_markdown.client.markdown.FtbNativeBlockParser;
import com.quest_markdown.client.markdown.QuestMarkdownRenderHook;
import dev.ftb.mods.ftblibrary.ui.BlankPanel;
import dev.ftb.mods.ftblibrary.ui.Panel;
import dev.ftb.mods.ftblibrary.ui.TextField;
import dev.ftb.mods.ftblibrary.ui.Widget;
import dev.ftb.mods.ftblibrary.util.client.ImageComponent;
import dev.ftb.mods.ftbquests.client.gui.ImageComponentWidget;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.translation.TranslationKey;
import dev.ftb.mods.ftbquests.util.TextUtils;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.function.BiConsumer;

// 仅在旧版 FTB Quests（<= 2101.1.39）启用：适配旧版 addDescriptionText、四参数 editDescLine 与 ImageComponentWidget。
@Mixin(value = ViewQuestPanel.class, remap = false)
public abstract class ViewQuestPanelLegacyMixin implements FtbNativeBlockHost {
    @Unique
    private static volatile Constructor<?> quest_markdown$descFieldCtor;

    @Shadow
    private Quest quest;

    @Shadow
    private BlankPanel panelText;

    @Unique
    private int quest_markdown$currentDescLineIndex = -1;

    @Shadow
    private ImageComponent findImageComponent(Component component) {
        throw new AssertionError();
    }

    // 记录当前正在构建的描述行索引，便于获取未经过 FTB TextComponentParser 解析的原始描述文本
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

    // 拦截普通描述文本加入 panelText 的操作，将 {quest_markdown:...} 展开为完整 Markdown 控件序列
    @WrapOperation(
            method = "addDescriptionText",
            at = @At(
                    value = "INVOKE",
                    target = "Ldev/ftb/mods/ftblibrary/ui/BlankPanel;add(Ldev/ftb/mods/ftblibrary/ui/Widget;)V",
                    ordinal = 2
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

    // 拦截来自外部 .md 内嵌 FTB 原生控件的误触发编辑（负哨兵行号）
    @Inject(method = "editDescLine", at = @At("HEAD"), cancellable = true)
    private void quest_markdown$guard_embedded_ftb_edit(Widget widget, int line, boolean context, Object type, CallbackInfo ci) {
        if (line <= FtbNativeBlockHost.EMBEDDED_FTB_READONLY_LINE) {
            ci.cancel();
        }
    }

    // 直接复用旧版 FTB Quests 原生控件（ImageComponentWidget 与 ViewQuestPanel$QuestDescriptionField）渲染 ```ftb 块内条目
    @Override
    public void quest_markdown$appendNativeFtbEntry(String rawEntry, int availableWidth) {
        HolderLookup.Provider lookup = (this.quest != null && this.quest.getQuestFile() != null)
                ? this.quest.getQuestFile().holderLookup()
                : null;
        Component parsed = FtbNativeBlockParser.parseRawEntry(rawEntry, lookup);
        if (this.findImageComponent(parsed) == null && parsed.getString().contains("\n")) {
            TextUtils.processComponentWithPossibleNewlines(parsed, part -> this.quest_markdown$addSingleNativePart(part, availableWidth));
        } else {
            this.quest_markdown$addSingleNativePart(parsed, availableWidth);
        }
    }

    @Unique
    private void quest_markdown$addSingleNativePart(Component component, int availableWidth) {
        ViewQuestPanel self = (ViewQuestPanel) (Object) this;
        ImageComponent imageComponent = this.findImageComponent(component);
        if (imageComponent != null) {
            ImageComponentWidget imgWidget = new ImageComponentWidget(
                    self,
                    this.panelText,
                    imageComponent,
                    FtbNativeBlockHost.EMBEDDED_FTB_READONLY_LINE
            ).layout(availableWidth);
            this.panelText.add(imgWidget);
            return;
        }

        TextField field = quest_markdown$createReadonlyDescriptionField(self, this.panelText);
        field.setMaxWidth(availableWidth);
        field.setSpacing(9);
        field.setText(component);
        field.setWidth(availableWidth);
        this.panelText.add(field);
    }

    @Unique
    private static TextField quest_markdown$createReadonlyDescriptionField(ViewQuestPanel self, BlankPanel panelText) {
        try {
            Constructor<?> ctor = quest_markdown$descFieldCtor;
            if (ctor == null) {
                Class<?> inner = Class.forName("dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel$QuestDescriptionField");
                ctor = inner.getDeclaredConstructor(
                        ViewQuestPanel.class,
                        Panel.class,
                        boolean.class,
                        TranslationKey.class,
                        BiConsumer.class
                );
                ctor.setAccessible(true);
                quest_markdown$descFieldCtor = ctor;
            }
            BiConsumer<Boolean, Widget> noop = (ctx, w) -> {};
            return (TextField) ctor.newInstance(self, panelText, Boolean.FALSE, TranslationKey.QUEST_DESC, noop);
        } catch (Throwable throwable) {
            QuestMarkdown.LOGGER.warn("Failed to instantiate native QuestDescriptionField, falling back to TextField: {}", throwable.getMessage());
            return new TextField(panelText);
        }
    }
}
