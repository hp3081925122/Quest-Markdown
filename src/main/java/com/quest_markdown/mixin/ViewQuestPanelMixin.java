package com.quest_markdown.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.ClientMarkdownCache;
import com.quest_markdown.client.MarkdownEditorActions;
import com.quest_markdown.client.markdown.FtbNativeBlockHost;
import com.quest_markdown.client.markdown.FtbNativeBlockParser;
import com.quest_markdown.client.markdown.MarkdownWidgetRenderer;
import com.quest_markdown.client.markdown.QuestAutoWidthHelper;
import com.quest_markdown.client.markdown.VanillaDescriptionMathParser;
import com.quest_markdown.config.QuestMarkdownConfig;
import com.quest_markdown.doc.MarkdownDocumentReference;
import dev.ftb.mods.ftblibrary.client.gui.widget.BaseScreen;
import dev.ftb.mods.ftblibrary.client.gui.widget.BlankPanel;
import dev.ftb.mods.ftblibrary.client.gui.widget.ContextMenu;
import dev.ftb.mods.ftblibrary.client.gui.widget.ContextMenuItem;
import dev.ftb.mods.ftblibrary.client.gui.widget.ModalPanel;
import dev.ftb.mods.ftblibrary.client.gui.widget.Panel;
import dev.ftb.mods.ftblibrary.client.gui.widget.TextField;
import dev.ftb.mods.ftblibrary.client.gui.widget.Widget;
import dev.ftb.mods.ftblibrary.client.util.ImageComponent;
import dev.ftb.mods.ftbquests.client.gui.ImageComponentWidget;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.quest.translation.TranslationKey;
import dev.ftb.mods.ftbquests.util.TextUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BiConsumer;

// 在 ViewQuestPanel 展开渲染外部 Markdown 文档，并在编辑菜单中提供文档插入入口
@Mixin(value = ViewQuestPanel.class, remap = false)
public abstract class ViewQuestPanelMixin extends ModalPanel implements FtbNativeBlockHost {
    @Unique
    private static volatile Constructor<?> quest_markdown$descFieldCtor;

    @Shadow
    private Quest quest;

    @Shadow
    private BlankPanel panelText;

    @Unique
    private int quest_markdown$currentDescLineIndex = -1;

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

    @Shadow
    private ImageComponent findImageComponent(Component component) {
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
                    target = "Ldev/ftb/mods/ftblibrary/client/gui/widget/BlankPanel;add(Ldev/ftb/mods/ftblibrary/client/gui/widget/Widget;)V",
                    ordinal = 2
            )
    )
    private void quest_markdown$render_external_markdown(
            BlankPanel targetPanel,
            Widget widget,
            Operation<Void> original
    ) {
        if (!(widget instanceof TextField textField)) {
            original.call(targetPanel, widget);
            return;
        }
        Component rawComponent = ((TextFieldAccessor) textField).quest_markdown$getRawText();
        if (rawComponent == null) {
            original.call(targetPanel, widget);
            return;
        }

        String rawLine = null;
        if (this.quest != null && this.quest_markdown$currentDescLineIndex >= 0) {
            List<String> rawLines = this.quest.getRawDescription();
            if (this.quest_markdown$currentDescLineIndex < rawLines.size()) {
                rawLine = rawLines.get(this.quest_markdown$currentDescLineIndex);
            }
        }

        Optional<String> docPathOpt = rawLine != null
                ? MarkdownDocumentReference.parse(rawLine)
                : Optional.empty();
        if (docPathOpt.isEmpty()) {
            docPathOpt = MarkdownDocumentReference.parse(rawComponent.getString());
        }
        if (docPathOpt.isEmpty()) {
            // 未引用外部 .md 时，按配置支持在原生任务描述行中直接渲染 $...$ 与 $$...$$ LaTeX 公式
            if (QuestMarkdownConfig.ENABLE_MATH_IN_VANILLA_DESCRIPTIONS.get()) {
                Optional<VanillaDescriptionMathParser.ParsedVanillaMath> vanillaMath = rawLine != null
                        ? VanillaDescriptionMathParser.parseRawLineIfContainsMath(rawLine)
                        : VanillaDescriptionMathParser.parseIfContainsMath(rawComponent);
                if (vanillaMath.isPresent()) {
                    boolean canEdit = this.quest != null && this.quest.getQuestFile() != null && this.quest.getQuestFile().canEdit();
                    MarkdownWidgetRenderer.VanillaMathEditContext editCtx = (this.quest != null && rawLine != null && this.quest_markdown$currentDescLineIndex >= 0)
                            ? new MarkdownWidgetRenderer.VanillaMathEditContext(
                                    (ViewQuestPanel) (Object) this,
                                    this.quest,
                                    this.quest_markdown$currentDescLineIndex,
                                    rawLine,
                                    canEdit
                            )
                            : null;
                    MarkdownWidgetRenderer.appendVanillaMath(targetPanel, vanillaMath.get(), textField, this.panelText.getWidth(), editCtx);
                    return;
                }
            }
            original.call(targetPanel, widget);
            return;
        }

        String docPath = docPathOpt.get();
        ViewQuestPanel self = (ViewQuestPanel) (Object) this;
        ClientMarkdownCache.CachedDocument doc = ClientMarkdownCache.getOrRequest(docPath, self);

        switch (doc.status()) {
            case READY -> {
                if (doc.blocks().isEmpty()) {
                    original.call(targetPanel, widget);
                } else {
                    long renderStartNs = System.nanoTime();
                    MarkdownWidgetRenderer.appendBlocks(targetPanel, doc.blocks(), this.panelText.getWidth(), docPath, self);
                    double renderMs = (System.nanoTime() - renderStartNs) / 1_000_000.0D;
                    QuestMarkdown.LOGGER.info(
                            "Appended Markdown blocks for '{}' ({} blocks, width={}) in {} ms",
                            docPath,
                            doc.blocks().size(),
                            this.panelText.getWidth(),
                            String.format(Locale.ROOT, "%.2f", renderMs)
                    );
                }
            }
            case LOADING -> {
                textField.setText(Component.translatable("quest_markdown.loading", docPath).withStyle(ChatFormatting.GRAY));
                original.call(targetPanel, textField);
            }
            case MISSING -> {
                textField.setText(Component.translatable("quest_markdown.missing", docPath).withStyle(ChatFormatting.RED));
                original.call(targetPanel, textField);
            }
            case ERROR -> {
                textField.setText(Component.translatable("quest_markdown.error", docPath, doc.errorMessage()).withStyle(ChatFormatting.RED));
                original.call(targetPanel, textField);
            }
        }
    }

    // 在编辑按钮右键菜单中追加“插入 Markdown 文档”入口
    @WrapOperation(
            method = "openEditButtonContextMenu",
            at = @At(
                    value = "INVOKE",
                    target = "Ldev/ftb/mods/ftblibrary/client/gui/widget/BaseScreen;openContextMenu(Ljava/util/List;)Ldev/ftb/mods/ftblibrary/client/gui/widget/ContextMenu;"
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

    // 拦截来自外部 .md 内嵌 FTB 原生控件的误触发编辑（负哨兵行号），避免编辑模式下右键或双击破坏外部文档引用行
    @Inject(method = "editDescLine", at = @At("HEAD"), cancellable = true)
    private void quest_markdown$guard_embedded_ftb_edit(Widget widget, int line, boolean context, Object type, CallbackInfo ci) {
        if (line <= FtbNativeBlockHost.EMBEDDED_FTB_READONLY_LINE) {
            ci.cancel();
        }
    }

    // 直接复用 26.1.2 FTB Quests 原生解析与控件（ImageComponentWidget 与 ViewQuestPanel$QuestDescriptionField）渲染 ```ftb 块内条目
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
            // 直接构造并按 FTB 规则布局，避免依赖在 FTB Quests 26.1.2.10 中移除的 makeImageComponentWidget，
            // 同时兼容 26.1.2.8（无 ImageComponentWidget.layout 方法）与 26.1.2.10+。
            ImageComponentWidget imgWidget = new ImageComponentWidget(
                    self,
                    this.panelText,
                    imageComponent,
                    FtbNativeBlockHost.EMBEDDED_FTB_READONLY_LINE
            );
            int containerWidth = availableWidth > 0 ? availableWidth : this.panelText.width;
            if (imageComponent.isFit() && imgWidget.width > 0) {
                double scale = (double) containerWidth / (double) imgWidget.width;
                imgWidget.setSize((int) (imgWidget.width * scale), (int) (imgWidget.height * scale));
            } else if (imageComponent.getAlign() == ImageComponent.ImageAlign.CENTER) {
                imgWidget.setX((containerWidth - imgWidget.width) / 2);
            } else if (imageComponent.getAlign() == ImageComponent.ImageAlign.RIGHT) {
                imgWidget.setX(containerWidth - imgWidget.width);
            } else {
                imgWidget.setX(0);
            }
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
