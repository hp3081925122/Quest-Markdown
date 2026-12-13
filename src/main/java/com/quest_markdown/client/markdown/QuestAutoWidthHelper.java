package com.quest_markdown.client.markdown;

import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.ClientMarkdownCache;
import com.quest_markdown.client.MarkdownEditorActions;
import com.quest_markdown.config.QuestMarkdownConfig;
import com.quest_markdown.doc.MarkdownDocumentReference;
import com.quest_markdown.doc.QuestAutoWidthAccess;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import dev.ftb.mods.ftbquests.quest.Quest;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

// 根据任务引用的 Markdown 文档内容自动计算并维护任务的 min_width，防止默认超窄弹窗，同时避免覆盖作者手动配置
public final class QuestAutoWidthHelper {
    private QuestAutoWidthHelper() {
    }

    public static List<String> extractReferencedDocs(Quest quest) {
        if (quest == null) {
            return List.of();
        }
        Set<String> uniqueDocs = new LinkedHashSet<>();
        for (String rawLine : quest.getRawDescription()) {
            if (rawLine != null && rawLine.indexOf(':') >= 0) {
                MarkdownDocumentReference.parse(rawLine).ifPresent(uniqueDocs::add);
            }
        }
        if (uniqueDocs.isEmpty()) {
            for (Component component : FtbQuestCompat.current().extractDescriptionComponents(quest)) {
                String plain = component.getString();
                if (plain.indexOf(':') >= 0) {
                    MarkdownDocumentReference.parse(plain).ifPresent(uniqueDocs::add);
                }
            }
        }
        return uniqueDocs.isEmpty() ? List.of() : new ArrayList<>(uniqueDocs);
    }

    // 在 ViewQuestPanel.addWidgets() 开头预取文档并在编辑模式下按规则自动应用或还原 min_width
    public static void prepareAndApplyAutoWidth(Quest quest, ViewQuestPanel panel, boolean canEdit) {
        if (quest == null || !QuestMarkdownConfig.ENABLE_AUTO_WINDOW_WIDTH.get()) {
            return;
        }
        List<String> docs = extractReferencedDocs(quest);
        if (docs.isEmpty()) {
            if (canEdit && (Object) quest instanceof QuestAutoWidthAccess access) {
                restoreOrClearAutoWidth(quest, access);
            }
            return;
        }

        int recommended = computeRecommendedWidth(docs, panel, true);
        if (recommended <= 0) {
            return;
        }

        if (!canEdit || !((Object) quest instanceof QuestAutoWidthAccess access)) {
            return;
        }

        String currentSignature = String.join("|", docs);
        String recordedSignature = access.quest_markdown$getAutoDocs();
        int recordedAutoWidth = access.quest_markdown$getAutoWidth();
        int currentMinWidth = quest.getMinWidth();

        if (currentMinWidth == 0) {
            // min_width 为默认值 0（首次引用或作者手动归零重置）：按当前文档自动写入一次推荐宽度
            applyAndSync(quest, access, recommended, currentSignature);
            return;
        }

        if (recordedSignature.isEmpty()) {
            // 作者在引用前已手动设过非 0 宽度：保留作者设置，仅记录当前文档签名
            access.quest_markdown$setAutoDocs(currentSignature);
            access.quest_markdown$setAutoWidth(0);
            QuestMarkdown.LOGGER.debug(
                    "Preserved existing manual min_width {} for quest {} when attaching Markdown docs [{}]",
                    currentMinWidth,
                    quest.getCodeString(),
                    currentSignature
            );
            return;
        }

        if (!recordedSignature.equals(currentSignature)) {
            if (recordedAutoWidth > 0 && currentMinWidth == recordedAutoWidth) {
                // 当前宽度仍为本模组上次自动写入的值：按新文档内容重新计算并更新一次自动宽度
                applyAndSync(quest, access, recommended, currentSignature);
            } else {
                // 作者已手动修改过宽度：保留作者设置，仅更新文档签名并清除自动宽度标记
                access.quest_markdown$setAutoDocs(currentSignature);
                access.quest_markdown$setAutoWidth(0);
                if (recordedAutoWidth > 0) {
                    MarkdownEditorActions.syncEditedQuest(quest);
                }
                QuestMarkdown.LOGGER.debug(
                        "Preserved manual min_width {} for quest {} after Markdown docs changed from [{}] to [{}]",
                        currentMinWidth,
                        quest.getCodeString(),
                        recordedSignature,
                        currentSignature
                );
            }
        }
    }

    // 所有 Markdown 文档引用被移除后，若当前宽度仍为本模组自动写入的值，则还原为默认 0；否则保留作者手动宽度
    private static void restoreOrClearAutoWidth(Quest quest, QuestAutoWidthAccess access) {
        String recordedSignature = access.quest_markdown$getAutoDocs();
        int recordedAutoWidth = access.quest_markdown$getAutoWidth();
        if (recordedSignature.isEmpty() && recordedAutoWidth <= 0) {
            return;
        }

        int currentMinWidth = quest.getMinWidth();
        if (recordedAutoWidth > 0 && currentMinWidth == recordedAutoWidth) {
            access.quest_markdown$setMinWidth(0);
            access.quest_markdown$setAutoWidth(0);
            access.quest_markdown$setAutoDocs("");
            MarkdownEditorActions.syncEditedQuest(quest);
            QuestMarkdown.LOGGER.info(
                    "Restored auto-adjusted quest {} min_width from {} back to 0 after removing Markdown docs [{}]",
                    quest.getCodeString(),
                    currentMinWidth,
                    recordedSignature
            );
            return;
        }

        access.quest_markdown$setAutoWidth(0);
        access.quest_markdown$setAutoDocs("");
        if (recordedAutoWidth > 0) {
            MarkdownEditorActions.syncEditedQuest(quest);
        }
        QuestMarkdown.LOGGER.debug(
                "Cleared Markdown auto-width metadata for quest {} while preserving manual min_width {} (recordedAutoWidth={}, prevDocs=[{}])",
                quest.getCodeString(),
                currentMinWidth,
                recordedAutoWidth,
                recordedSignature
        );
    }

    // 非编辑模式或尚未写入 min_width 时的运行时兜底宽度，确保玩家打开也绝不出现超窄长条
    public static int resolveRuntimeFallbackWidth(Quest quest, ViewQuestPanel panel) {
        if (quest == null || !QuestMarkdownConfig.ENABLE_AUTO_WINDOW_WIDTH.get()) {
            return 0;
        }
        List<String> docs = extractReferencedDocs(quest);
        if (docs.isEmpty()) {
            return 0;
        }
        int recommended = computeRecommendedWidth(docs, panel, false);
        if (recommended <= 0) {
            return 0;
        }
        int guiWidth = panel.getGui() != null ? panel.getGui().width : 0;
        if (guiWidth > 260) {
            recommended = Math.min(recommended, guiWidth - 40);
        }
        return recommended;
    }

    private static void applyAndSync(Quest quest, QuestAutoWidthAccess access, int recommended, String signature) {
        int guiSafeWidth = recommended;
        access.quest_markdown$setMinWidth(guiSafeWidth);
        access.quest_markdown$setAutoWidth(guiSafeWidth);
        access.quest_markdown$setAutoDocs(signature);
        MarkdownEditorActions.syncEditedQuest(quest);
        QuestMarkdown.LOGGER.info(
                "Auto-adjusted quest {} min_width to {} for Markdown docs [{}]",
                quest.getCodeString(),
                guiSafeWidth,
                signature
        );
    }

    private static int computeRecommendedWidth(List<String> docs, ViewQuestPanel panel, boolean triggerFetch) {
        int minWidth = QuestMarkdownConfig.AUTO_WINDOW_MIN_WIDTH.get();
        int maxWidth = Math.max(minWidth, QuestMarkdownConfig.AUTO_WINDOW_MAX_WIDTH.get());

        int maxEstimated = 0;
        boolean anyReady = false;
        String fontSignature = MarkdownFontManager.currentSignature();
        for (String docPath : docs) {
            ClientMarkdownCache.CachedDocument cached = triggerFetch
                    ? ClientMarkdownCache.getOrRequest(docPath, panel)
                    : ClientMarkdownCache.peek(docPath);
            if (cached == null || cached.status() == ClientMarkdownCache.Status.LOADING) {
                // 仍有文档在异步加载中，等全部就绪后再统一计算，避免半途错算
                return 0;
            }
            if (cached.status() == ClientMarkdownCache.Status.READY && !cached.blocks().isEmpty()) {
                anyReady = true;
                Integer cachedEst = ClientMarkdownCache.getCachedEstimatedWidth(
                        docPath,
                        cached.lastModified(),
                        fontSignature,
                        minWidth,
                        maxWidth
                );
                int est;
                if (cachedEst != null) {
                    est = cachedEst;
                } else {
                    est = MarkdownWidgetRenderer.estimatePreferredWindowWidth(cached.blocks(), minWidth, maxWidth);
                    ClientMarkdownCache.putCachedEstimatedWidth(
                            docPath,
                            cached.lastModified(),
                            fontSignature,
                            minWidth,
                            maxWidth,
                            est
                    );
                }
                maxEstimated = Math.max(maxEstimated, est);
            }
        }
        return anyReady ? maxEstimated : 0;
    }
}
