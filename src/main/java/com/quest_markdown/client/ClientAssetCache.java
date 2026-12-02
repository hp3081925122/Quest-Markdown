package com.quest_markdown.client;

import com.quest_markdown.client.markdown.AnimatedGifCache;
import com.quest_markdown.client.markdown.RenderedImageCache;
import com.quest_markdown.network.QuestMarkdownNetwork;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// 客户端本地文档目录图片/GIF 资产缓存：按需向服务端请求并自动解码为静态贴图或动图
public final class ClientAssetCache {
    private static final long REVALIDATE_INTERVAL_MS = 2000L;

    private static final Map<String, CachedAsset> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_REQUEST_TIME = new ConcurrentHashMap<>();

    private ClientAssetCache() {
    }

    public enum Status {
        LOADING,
        READY_STATIC,
        READY_GIF,
        MISSING,
        ERROR
    }

    public record CachedAsset(
            Status status,
            long lastModified,
            @Nullable RenderedImageCache.RenderedTexture staticTexture,
            @Nullable AnimatedGifCache.DecodedGif gif,
            String errorMessage
    ) {
        public static CachedAsset loading() {
            return new CachedAsset(Status.LOADING, 0L, null, null, "");
        }
    }

    public static CachedAsset getOrRequest(String docContextPath, String relativeAssetPath) {
        String safeDoc = docContextPath == null ? "" : docContextPath;
        String lang = currentClientLanguage();
        String cacheKey = safeDoc + "|" + lang + "|" + relativeAssetPath;
        CachedAsset existing = CACHE.get(cacheKey);
        long now = System.currentTimeMillis();
        Long lastReq = LAST_REQUEST_TIME.get(cacheKey);
        boolean shouldRequest = existing == null || lastReq == null || (now - lastReq) >= REVALIDATE_INTERVAL_MS;
        if (shouldRequest && Minecraft.getInstance().getConnection() != null) {
            LAST_REQUEST_TIME.put(cacheKey, now);
            long knownLastModified = existing != null ? existing.lastModified() : 0L;
            ClientPacketDistributor.sendToServer(new QuestMarkdownNetwork.RequestAssetPayload(
                    cacheKey,
                    relativeAssetPath,
                    safeDoc,
                    lang,
                    knownLastModified
            ));
        }
        return existing != null ? existing : CachedAsset.loading();
    }

    private static String currentClientLanguage() {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getLanguageManager() != null && mc.getLanguageManager().getSelected() != null) {
            return mc.getLanguageManager().getSelected();
        }
        return "en_us";
    }

    public static void onAssetSynced(QuestMarkdownNetwork.SyncAssetPayload payload) {
        String key = payload.cacheKey();
        String path = payload.assetPath();
        if (payload.unchanged() && CACHE.containsKey(key)) {
            return;
        }
        if (!payload.found()) {
            CachedAsset failed = payload.errorMessage().isEmpty()
                    ? new CachedAsset(Status.MISSING, 0L, null, null, "")
                    : new CachedAsset(Status.ERROR, 0L, null, null, payload.errorMessage());
            CACHE.put(key, failed);
            ClientMarkdownCache.refreshActivePanelIfOpen();
            return;
        }

        byte[] data = payload.bytes();
        String versionKey = "local_asset|" + key + "|" + payload.lastModified();
        if (AnimatedGifCache.isGifBytes(data) || path.toLowerCase().endsWith(".gif")) {
            AnimatedGifCache.DecodedGif gif = AnimatedGifCache.getOrDecode(versionKey, data);
            CachedAsset entry = gif.isReady()
                    ? new CachedAsset(Status.READY_GIF, payload.lastModified(), null, gif, "")
                    : new CachedAsset(Status.ERROR, 0L, null, null, gif.errorMessage());
            CACHE.put(key, entry);
        } else {
            RenderedImageCache.RenderedTexture tex = RenderedImageCache.getOrCreate("local_img", versionKey, () -> {
                try {
                    BufferedImage img = ImageIO.read(new ByteArrayInputStream(data));
                    if (img == null) {
                        return RenderedImageCache.RenderOutput.error("Unsupported image format");
                    }
                    return RenderedImageCache.RenderOutput.ok(img, 1.0F);
                } catch (Exception e) {
                    return RenderedImageCache.RenderOutput.error(e.getMessage());
                }
            });
            CachedAsset entry = tex.isReady()
                    ? new CachedAsset(Status.READY_STATIC, payload.lastModified(), tex, null, "")
                    : new CachedAsset(Status.ERROR, 0L, null, null, tex.errorMessage());
            CACHE.put(key, entry);
        }
        ClientMarkdownCache.refreshActivePanelIfOpen();
    }

    public static void clearAll() {
        CACHE.clear();
        LAST_REQUEST_TIME.clear();
    }
}
