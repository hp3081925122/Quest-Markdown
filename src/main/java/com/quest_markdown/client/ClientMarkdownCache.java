package com.quest_markdown.client;

import com.quest_markdown.client.markdown.MarkdownBlock;
import com.quest_markdown.client.markdown.MarkdownFontManager;
import com.quest_markdown.client.markdown.MarkdownParser;
import com.quest_markdown.network.QuestMarkdownNetwork;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

// 客户端 Markdown 文档缓存与按需刷新管理器
public final class ClientMarkdownCache {
    private static final long REVALIDATE_INTERVAL_MS = 1000L;

    private static final Map<String, CachedDocument> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_REQUEST_TIME = new ConcurrentHashMap<>();
    private static WeakReference<ViewQuestPanel> activePanel = new WeakReference<>(null);
    private static Consumer<List<String>> pendingDocListCallback;

    private ClientMarkdownCache() {
    }

    public enum Status {
        LOADING,
        READY,
        MISSING,
        ERROR
    }

    public record CachedDocument(
            Status status,
            long lastModified,
            String content,
            String errorMessage,
            List<MarkdownBlock> blocks
    ) {
        public static CachedDocument loading() {
            return new CachedDocument(Status.LOADING, 0L, "", "", List.of());
        }
    }

    public static CachedDocument peek(String docPath) {
        return CACHE.get(cacheKey(docPath, currentLanguage()));
    }

    public static CachedDocument getOrRequest(String docPath, ViewQuestPanel panel) {
        activePanel = new WeakReference<>(panel);
        String lang = currentLanguage();
        String key = cacheKey(docPath, lang);
        CachedDocument cached = CACHE.get(key);

        long now = System.currentTimeMillis();
        Long lastReq = LAST_REQUEST_TIME.get(key);
        boolean shouldRequest = cached == null || lastReq == null || (now - lastReq) >= REVALIDATE_INTERVAL_MS;
        if (shouldRequest && Minecraft.getInstance().getConnection() != null) {
            LAST_REQUEST_TIME.put(key, now);
            long knownLastModified = cached == null ? 0L : cached.lastModified();
            ClientPacketDistributor.sendToServer(new QuestMarkdownNetwork.RequestDocPayload(docPath, lang, knownLastModified));
        }

        return cached != null ? cached : CachedDocument.loading();
    }

    public static void requestDocumentList(Consumer<List<String>> callback) {
        pendingDocListCallback = callback;
        if (Minecraft.getInstance().getConnection() != null) {
            ClientPacketDistributor.sendToServer(new QuestMarkdownNetwork.RequestDocListPayload());
        } else {
            callback.accept(List.of());
            pendingDocListCallback = null;
        }
    }

    public static void onDocumentSynced(QuestMarkdownNetwork.SyncDocPayload payload) {
        String key = cacheKey(payload.docPath(), payload.clientLanguage());
        if (payload.unchanged() && CACHE.containsKey(key)) {
            return;
        }

        CachedDocument updated;
        if (payload.found()) {
            List<MarkdownBlock> blocks = MarkdownParser.parse(payload.content());
            updated = new CachedDocument(Status.READY, payload.lastModified(), payload.content(), "", blocks);
        } else if (!payload.errorMessage().isEmpty()) {
            updated = new CachedDocument(Status.ERROR, 0L, "", payload.errorMessage(), List.of());
        } else {
            updated = new CachedDocument(Status.MISSING, 0L, "", "", List.of());
        }

        CACHE.put(key, updated);
        refreshActivePanel();
    }

    public static void onDocumentListSynced(List<String> documents) {
        Consumer<List<String>> callback = pendingDocListCallback;
        pendingDocListCallback = null;
        if (callback != null) {
            callback.accept(documents);
        }
    }

    public static void onServerReload() {
        CACHE.clear();
        LAST_REQUEST_TIME.clear();
        MarkdownFontManager.invalidate();
        com.quest_markdown.client.markdown.RenderedImageCache.clearAll();
        com.quest_markdown.client.markdown.AnimatedGifCache.clearAll();
        ClientAssetCache.clearAll();
        refreshActivePanel();
    }

    public static void clearAll() {
        CACHE.clear();
        LAST_REQUEST_TIME.clear();
        com.quest_markdown.client.markdown.RenderedImageCache.clearAll();
        com.quest_markdown.client.markdown.AnimatedGifCache.clearAll();
        ClientAssetCache.clearAll();
    }

    public static void refreshActivePanelIfOpen() {
        refreshActivePanel();
    }

    private static void refreshActivePanel() {
        ViewQuestPanel panel = activePanel.get();
        if (panel != null && panel.getGui() != null) {
            panel.refreshWidgets();
        }
    }

    private static String currentLanguage() {
        Minecraft mc = Minecraft.getInstance();
        return mc.getLanguageManager() != null ? mc.getLanguageManager().getSelected() : "en_us";
    }

    private static String cacheKey(String docPath, String lang) {
        return lang + "|" + docPath;
    }
}
