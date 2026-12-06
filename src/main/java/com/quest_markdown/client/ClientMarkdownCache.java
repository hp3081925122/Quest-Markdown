package com.quest_markdown.client;

import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.markdown.LatexMathRenderer;
import com.quest_markdown.client.markdown.MarkdownBlock;
import com.quest_markdown.client.markdown.MarkdownFontManager;
import com.quest_markdown.client.markdown.MarkdownParser;
import com.quest_markdown.client.markdown.MermaidFlowchartRenderer;
import com.quest_markdown.client.markdown.RenderedImageCache;
import com.quest_markdown.network.QuestMarkdownNetwork;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

// 客户端 Markdown 文档缓存、后台解析/预渲染协调器与按需刷新管理器
public final class ClientMarkdownCache {
    private static final long REVALIDATE_INTERVAL_MS = 1000L;

    private static final Map<String, CachedDocument> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_REQUEST_TIME = new ConcurrentHashMap<>();
    private static final Map<String, Long> IN_FLIGHT_PREPARES = new ConcurrentHashMap<>();
    private static final Map<String, Integer> ESTIMATED_WIDTH_CACHE = new ConcurrentHashMap<>();
    private static final AtomicLong SESSION_GENERATION = new AtomicLong(1L);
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

    public static long currentSessionGeneration() {
        return SESSION_GENERATION.get();
    }

    public static CachedDocument peek(String docPath) {
        return CACHE.get(cacheKey(docPath, currentLanguage()));
    }

    @Nullable
    public static Integer getCachedEstimatedWidth(String docPath, long lastModified, String fontSignature, int minWidth, int maxWidth) {
        return ESTIMATED_WIDTH_CACHE.get(widthCacheKey(docPath, lastModified, fontSignature, minWidth, maxWidth));
    }

    public static void putCachedEstimatedWidth(String docPath, long lastModified, String fontSignature, int minWidth, int maxWidth, int width) {
        if (ESTIMATED_WIDTH_CACHE.size() > 256) {
            ESTIMATED_WIDTH_CACHE.clear();
        }
        ESTIMATED_WIDTH_CACHE.put(widthCacheKey(docPath, lastModified, fontSignature, minWidth, maxWidth), width);
    }

    public static CachedDocument getOrRequest(String docPath, ViewQuestPanel panel) {
        activePanel = new WeakReference<>(panel);
        String lang = currentLanguage();
        String key = cacheKey(docPath, lang);
        CachedDocument cached = CACHE.get(key);

        long now = System.currentTimeMillis();
        Long lastReq = LAST_REQUEST_TIME.get(key);
        // 正在等待首次响应或距离上次请求不足节流间隔时不重复发包，避免同帧多次 addWidgets 引发连环回包与重复刷新
        boolean shouldRequest = lastReq == null || (now - lastReq) >= REVALIDATE_INTERVAL_MS;
        if (shouldRequest && Minecraft.getInstance().getConnection() != null) {
            LAST_REQUEST_TIME.put(key, now);
            long knownLastModified = cached == null ? 0L : cached.lastModified();
            PacketDistributor.sendToServer(new QuestMarkdownNetwork.RequestDocPayload(docPath, lang, knownLastModified));
        }

        return cached != null ? cached : CachedDocument.loading();
    }

    public static void requestDocumentList(Consumer<List<String>> callback) {
        pendingDocListCallback = callback;
        if (Minecraft.getInstance().getConnection() != null) {
            PacketDistributor.sendToServer(new QuestMarkdownNetwork.RequestDocListPayload());
        } else {
            callback.accept(List.of());
            pendingDocListCallback = null;
        }
    }

    public static void onDocumentSynced(QuestMarkdownNetwork.SyncDocPayload payload) {
        String key = cacheKey(payload.docPath(), payload.clientLanguage());
        CachedDocument existing = CACHE.get(key);
        if (payload.unchanged() && existing != null) {
            return;
        }

        if (!payload.found()) {
            IN_FLIGHT_PREPARES.remove(key);
            CachedDocument updated = !payload.errorMessage().isEmpty()
                    ? new CachedDocument(Status.ERROR, 0L, "", payload.errorMessage(), List.of())
                    : new CachedDocument(Status.MISSING, 0L, "", "", List.of());
            CACHE.put(key, updated);
            refreshActivePanel();
            return;
        }

        long lastModified = payload.lastModified();
        if (existing != null && existing.status() == Status.READY && existing.lastModified() == lastModified
                && existing.content().equals(payload.content())) {
            return;
        }
        Long preparingMod = IN_FLIGHT_PREPARES.get(key);
        if (preparingMod != null && preparingMod == lastModified) {
            return;
        }
        IN_FLIGHT_PREPARES.put(key, lastModified);

        // 在后台工作线程解析 Markdown 并离屏预渲染文档中的所有 LaTeX 公式与 Mermaid 流程图，避免阻塞主线程
        long expectedGen = SESSION_GENERATION.get();
        String rawContent = payload.content();
        String docPath = payload.docPath();

        QuestMarkdownClientWarmup.runAsync(() -> {
            if (SESSION_GENERATION.get() != expectedGen) {
                IN_FLIGHT_PREPARES.remove(key, lastModified);
                return;
            }
            long startNs = System.nanoTime();
            List<MarkdownBlock> blocks = MarkdownParser.parse(rawContent);
            int preRenderedVisuals = preRenderVisualBlocks(blocks);
            double bgMs = (System.nanoTime() - startNs) / 1_000_000.0D;
            QuestMarkdown.LOGGER.info(
                    "Prepared Markdown document '{}' on background thread in {} ms (blocks={}, preRenderedVisuals={})",
                    docPath,
                    String.format(Locale.ROOT, "%.2f", bgMs),
                    blocks.size(),
                    preRenderedVisuals
            );

            CachedDocument readyDoc = new CachedDocument(Status.READY, lastModified, rawContent, "", blocks);
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> {
                    IN_FLIGHT_PREPARES.remove(key, lastModified);
                    if (SESSION_GENERATION.get() != expectedGen) {
                        return;
                    }
                    CACHE.put(key, readyDoc);
                    refreshActivePanel();
                });
            } else {
                IN_FLIGHT_PREPARES.remove(key, lastModified);
            }
        });
    }

    // 扫描解析后的块列表并在后台线程预渲染所有 LaTeX 公式与 Mermaid 流程图
    private static int preRenderVisualBlocks(List<MarkdownBlock> blocks) {
        int count = 0;
        for (MarkdownBlock block : blocks) {
            if (block instanceof MarkdownBlock.MathBlock mathBlock) {
                LatexMathRenderer.preRenderBlock(mathBlock.latex(), null);
                count++;
            } else if (block instanceof MarkdownBlock.MermaidBlock mermaidBlock) {
                MermaidFlowchartRenderer.preRender(mermaidBlock.lines());
                count++;
            } else if (block instanceof MarkdownBlock.Paragraph paragraph) {
                count += preRenderInlineMath(paragraph.runs());
            } else if (block instanceof MarkdownBlock.Heading heading) {
                count += preRenderInlineMath(heading.runs());
            } else if (block instanceof MarkdownBlock.ListItem listItem) {
                count += preRenderInlineMath(listItem.runs());
            } else if (block instanceof MarkdownBlock.Blockquote blockquote) {
                for (List<MarkdownBlock.InlineRun> line : blockquote.lines()) {
                    count += preRenderInlineMath(line);
                }
            } else if (block instanceof MarkdownBlock.TableBlock table) {
                for (List<MarkdownBlock.InlineRun> headerCell : table.headers()) {
                    count += preRenderInlineMath(headerCell);
                }
                for (List<List<MarkdownBlock.InlineRun>> row : table.rows()) {
                    for (List<MarkdownBlock.InlineRun> cell : row) {
                        count += preRenderInlineMath(cell);
                    }
                }
            }
        }
        return count;
    }

    private static int preRenderInlineMath(List<MarkdownBlock.InlineRun> runs) {
        int count = 0;
        for (MarkdownBlock.InlineRun run : runs) {
            if (run.math()) {
                LatexMathRenderer.preRenderInline(run.text(), run.color());
                count++;
            }
        }
        return count;
    }

    public static void onDocumentListSynced(List<String> documents) {
        Consumer<List<String>> callback = pendingDocListCallback;
        pendingDocListCallback = null;
        if (callback != null) {
            callback.accept(documents);
        }
    }

    public static void onServerReload() {
        SESSION_GENERATION.incrementAndGet();
        CACHE.clear();
        LAST_REQUEST_TIME.clear();
        IN_FLIGHT_PREPARES.clear();
        ESTIMATED_WIDTH_CACHE.clear();
        MarkdownFontManager.invalidate();
        RenderedImageCache.clearAll();
        org.hp.hpslib.media.AnimatedGifCache.clearPrefix("qm:");
        ClientAssetCache.clearAll();
        refreshActivePanel();
    }

    // 切换存档/断开服务器时调用：清理会话级文档与图片缓存，但保留已预热的字体、JLaTeXMath 与 Mermaid 引擎
    public static void clearSessionCache() {
        SESSION_GENERATION.incrementAndGet();
        CACHE.clear();
        LAST_REQUEST_TIME.clear();
        IN_FLIGHT_PREPARES.clear();
        ESTIMATED_WIDTH_CACHE.clear();
        RenderedImageCache.clearPreRenderedOnly();
        org.hp.hpslib.media.AnimatedGifCache.clearPrefix("qm:");
        ClientAssetCache.clearAll();
        activePanel = new WeakReference<>(null);
        pendingDocListCallback = null;
    }

    public static void clearAll() {
        SESSION_GENERATION.incrementAndGet();
        CACHE.clear();
        LAST_REQUEST_TIME.clear();
        IN_FLIGHT_PREPARES.clear();
        ESTIMATED_WIDTH_CACHE.clear();
        RenderedImageCache.clearAll();
        org.hp.hpslib.media.AnimatedGifCache.clearPrefix("qm:");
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

    private static String widthCacheKey(String docPath, long lastModified, String fontSignature, int minWidth, int maxWidth) {
        return currentLanguage() + "|" + docPath + "|" + lastModified + "|" + fontSignature + "|" + minWidth + "|" + maxWidth;
    }
}
