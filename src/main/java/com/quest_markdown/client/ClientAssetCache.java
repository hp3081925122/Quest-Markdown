package com.quest_markdown.client;

import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.markdown.RenderedImageCache;
import com.quest_markdown.network.QuestMarkdownNetwork;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.PacketDistributor;
import org.hp.hpslib.media.AnimatedGifCache;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// 客户端本地文档目录图片/GIF 资产缓存：按需向服务端请求，静态图片在后台线程解码后回主线程上传纹理
public final class ClientAssetCache {
    private static final long REVALIDATE_INTERVAL_MS = 2000L;
    // 限制单张本地静态图片的最大像素边长，避免超大分辨率图片导致显存或内存异常占用
    private static final int MAX_STATIC_IMAGE_DIMENSION = 4096;

    private static final Map<String, CachedAsset> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_REQUEST_TIME = new ConcurrentHashMap<>();
    private static final Map<String, Long> IN_FLIGHT_DECODES = new ConcurrentHashMap<>();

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
        boolean shouldRequest = lastReq == null || (now - lastReq) >= REVALIDATE_INTERVAL_MS;
        if (shouldRequest && Minecraft.getInstance().getConnection() != null) {
            LAST_REQUEST_TIME.put(cacheKey, now);
            long knownLastModified = existing != null ? existing.lastModified() : 0L;
            PacketDistributor.sendToServer(new QuestMarkdownNetwork.RequestAssetPayload(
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
        long lastModified = payload.lastModified();
        CachedAsset existingAsset = CACHE.get(key);
        if (existingAsset != null && (existingAsset.status() == Status.READY_STATIC || existingAsset.status() == Status.READY_GIF)
                && existingAsset.lastModified() == lastModified) {
            return;
        }
        String versionKey = "qm:local_asset|" + key + "|" + lastModified;
        if (AnimatedGifCache.isGifBytes(data) || path.toLowerCase(Locale.ROOT).endsWith(".gif")) {
            // AnimatedGifCache 内部直接上传 DynamicTexture，需保留在渲染线程执行
            long startNs = System.nanoTime();
            AnimatedGifCache.DecodedGif gif = AnimatedGifCache.getOrDecode(versionKey, data);
            double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0D;
            QuestMarkdown.LOGGER.debug(
                    "Decoded GIF asset '{}' ({} bytes) in {} ms",
                    path,
                    data.length,
                    String.format(Locale.ROOT, "%.2f", elapsedMs)
            );
            CachedAsset entry = gif.isReady()
                    ? new CachedAsset(Status.READY_GIF, lastModified, null, gif, "")
                    : new CachedAsset(Status.ERROR, 0L, null, null, gif.errorMessage());
            CACHE.put(key, entry);
            ClientMarkdownCache.refreshActivePanelIfOpen();
            return;
        }

        Long decodingMod = IN_FLIGHT_DECODES.get(key);
        if (decodingMod != null && decodingMod == lastModified) {
            return;
        }
        IN_FLIGHT_DECODES.put(key, lastModified);

        // 静态本地图片在后台工作线程执行 ImageIO.read 解码，完成后回主线程快速上传为 DynamicTexture
        long expectedGen = ClientMarkdownCache.currentSessionGeneration();
        QuestMarkdownClientWarmup.runAsync(() -> {
            if (ClientMarkdownCache.currentSessionGeneration() != expectedGen) {
                IN_FLIGHT_DECODES.remove(key, lastModified);
                return;
            }
            long startNs = System.nanoTime();
            RenderedImageCache.RenderOutput decoded;
            try {
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(data));
                if (img == null) {
                    decoded = RenderedImageCache.RenderOutput.error("Unsupported image format");
                } else if (img.getWidth() > MAX_STATIC_IMAGE_DIMENSION || img.getHeight() > MAX_STATIC_IMAGE_DIMENSION) {
                    decoded = RenderedImageCache.RenderOutput.error(
                            "Image too large (" + img.getWidth() + "x" + img.getHeight() + " > "
                                    + MAX_STATIC_IMAGE_DIMENSION + "x" + MAX_STATIC_IMAGE_DIMENSION + ")"
                    );
                } else {
                    decoded = RenderedImageCache.RenderOutput.ok(img, 1.0F);
                }
            } catch (Exception e) {
                decoded = RenderedImageCache.RenderOutput.error(e.getMessage());
            }
            RenderedImageCache.putPreRendered("local_img", versionKey, decoded);
            double bgMs = (System.nanoTime() - startNs) / 1_000_000.0D;
            QuestMarkdown.LOGGER.debug(
                    "Decoded static image asset '{}' ({} bytes) on background thread in {} ms",
                    path,
                    data.length,
                    String.format(Locale.ROOT, "%.2f", bgMs)
            );

            RenderedImageCache.RenderOutput fallback = decoded;
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> {
                    IN_FLIGHT_DECODES.remove(key, lastModified);
                    if (ClientMarkdownCache.currentSessionGeneration() != expectedGen) {
                        return;
                    }
                    RenderedImageCache.RenderedTexture tex = RenderedImageCache.getOrCreate("local_img", versionKey, () -> fallback);
                    CachedAsset entry = tex.isReady()
                            ? new CachedAsset(Status.READY_STATIC, lastModified, tex, null, "")
                            : new CachedAsset(Status.ERROR, 0L, null, null, tex.errorMessage());
                    CACHE.put(key, entry);
                    ClientMarkdownCache.refreshActivePanelIfOpen();
                });
            } else {
                IN_FLIGHT_DECODES.remove(key, lastModified);
            }
        });
    }

    public static void clearAll() {
        CACHE.clear();
        LAST_REQUEST_TIME.clear();
        IN_FLIGHT_DECODES.clear();
    }
}
