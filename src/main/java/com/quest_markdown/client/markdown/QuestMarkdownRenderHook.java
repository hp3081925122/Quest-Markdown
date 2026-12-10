package com.quest_markdown.client.markdown;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.ClientMarkdownCache;
import com.quest_markdown.config.QuestMarkdownConfig;
import com.quest_markdown.doc.MarkdownDocumentReference;
import com.quest_markdown.mixin.TextFieldAccessor;
import dev.ftb.mods.ftblibrary.ui.BlankPanel;
import dev.ftb.mods.ftblibrary.ui.TextField;
import dev.ftb.mods.ftblibrary.ui.Widget;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import dev.ftb.mods.ftbquests.quest.Quest;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

// 复用任务描述行中外部 Markdown 文档展开与原生行内 LaTeX 数学公式渲染逻辑，供新旧 FTB Mixin 共用。
public final class QuestMarkdownRenderHook {
    private QuestMarkdownRenderHook() {
    }

    public static void handleDescriptionWidget(
            ViewQuestPanel self,
            Quest quest,
            BlankPanel panelText,
            int currentDescLineIndex,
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
        if (quest != null && currentDescLineIndex >= 0) {
            List<String> rawLines = quest.getRawDescription();
            if (currentDescLineIndex < rawLines.size()) {
                rawLine = rawLines.get(currentDescLineIndex);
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
                    boolean canEdit = quest != null && quest.getQuestFile() != null && quest.getQuestFile().canEdit();
                    MarkdownWidgetRenderer.VanillaMathEditContext editCtx = (quest != null && rawLine != null && currentDescLineIndex >= 0)
                            ? new MarkdownWidgetRenderer.VanillaMathEditContext(
                                    self,
                                    quest,
                                    currentDescLineIndex,
                                    rawLine,
                                    canEdit
                            )
                            : null;
                    MarkdownWidgetRenderer.appendVanillaMath(targetPanel, vanillaMath.get(), textField, panelText.getWidth(), editCtx);
                    return;
                }
            }
            original.call(targetPanel, widget);
            return;
        }

        String docPath = docPathOpt.get();
        ClientMarkdownCache.CachedDocument doc = ClientMarkdownCache.getOrRequest(docPath, self);

        switch (doc.status()) {
            case READY -> {
                if (doc.blocks().isEmpty()) {
                    original.call(targetPanel, widget);
                } else {
                    long renderStartNs = System.nanoTime();
                    MarkdownWidgetRenderer.appendBlocks(targetPanel, doc.blocks(), panelText.getWidth(), docPath, self);
                    double renderMs = (System.nanoTime() - renderStartNs) / 1_000_000.0D;
                    QuestMarkdown.LOGGER.info(
                            "Appended Markdown blocks for '{}' ({} blocks, width={}) in {} ms",
                            docPath,
                            doc.blocks().size(),
                            panelText.getWidth(),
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
}
