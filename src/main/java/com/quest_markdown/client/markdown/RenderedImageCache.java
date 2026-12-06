package com.quest_markdown.client.markdown;

import com.mojang.blaze3d.platform.NativeImage;
import com.quest_markdown.QuestMarkdown;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import org.hp.hpslib.media.DynamicTextureUtil;
import org.jetbrains.annotations.Nullable;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

// 客户端离屏渲染图片纹理缓存池：支持后台线程预渲染 BufferedImage 与主线程极速上传 DynamicTexture（带 LRU 显存释放）
public final class RenderedImageCache {
    private static final int MAX_ENTRIES = 128;
    private static final int MAX_PRE_RENDERED = 128;
    private static final Map<String, RenderedTexture> CACHE = new LinkedHashMap<>(64, 0.75F, true);
    private static final Map<String, RenderOutput> PRE_RENDERED = new ConcurrentHashMap<>();
    private static final AtomicInteger COUNTER = new AtomicInteger(0);

    private RenderedImageCache() {
    }

    public record RenderedTexture(
            @Nullable ResourceLocation textureId,
            int pixelWidth,
            int pixelHeight,
            float logicalWidth,
            float logicalHeight,
            @Nullable String errorMessage
    ) {
        public boolean isReady() {
            return textureId != null && pixelWidth > 0 && pixelHeight > 0 && errorMessage == null;
        }

        public static RenderedTexture error(String message) {
            return new RenderedTexture(null, 0, 0, 0.0F, 0.0F, message == null ? "Render failed" : message);
        }
    }

    public record RenderOutput(@Nullable BufferedImage image, float scale, @Nullable String errorMessage) {
        public static RenderOutput ok(BufferedImage image, float scale) {
            return new RenderOutput(image, scale, null);
        }

        public static RenderOutput error(String message) {
            return new RenderOutput(null, 1.0F, message);
        }
    }

    // 线程安全查询是否已存在 GPU 纹理缓存或后台预渲染缓冲，避免重复做 Java2D 绘制
    public static boolean hasCachedOrPreRendered(String namespaceTag, String sourceKey) {
        String cacheKey = buildCacheKey(namespaceTag, sourceKey);
        if (PRE_RENDERED.containsKey(cacheKey)) {
            return true;
        }
        synchronized (RenderedImageCache.class) {
            return CACHE.containsKey(cacheKey);
        }
    }

    // 供后台工作线程提交纯 CPU 离屏绘制完成的 BufferedImage，待主线程消费上传为 DynamicTexture
    public static void putPreRendered(String namespaceTag, String sourceKey, RenderOutput output) {
        if (output == null) {
            return;
        }
        String cacheKey = buildCacheKey(namespaceTag, sourceKey);
        synchronized (RenderedImageCache.class) {
            if (CACHE.containsKey(cacheKey)) {
                return;
            }
        }
        if (PRE_RENDERED.size() >= MAX_PRE_RENDERED) {
            Iterator<String> it = PRE_RENDERED.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        PRE_RENDERED.put(cacheKey, output);
    }

    public static synchronized RenderedTexture getOrCreate(String namespaceTag, String sourceKey, Supplier<RenderOutput> renderer) {
        String cacheKey = buildCacheKey(namespaceTag, sourceKey);
        RenderedTexture existing = CACHE.get(cacheKey);
        if (existing != null) {
            return existing;
        }

        long startNs = System.nanoTime();
        RenderOutput output = PRE_RENDERED.remove(cacheKey);
        boolean fromPreRendered = output != null;
        if (!fromPreRendered) {
            try {
                output = renderer.get();
            } catch (Throwable throwable) {
                QuestMarkdown.LOGGER.warn("Failed to render {} image: {}", namespaceTag, throwable.getMessage());
                RenderedTexture err = RenderedTexture.error(throwable.getMessage());
                putWithEviction(cacheKey, err);
                return err;
            }
        }

        if (output == null || output.errorMessage() != null || output.image() == null) {
            RenderedTexture err = RenderedTexture.error(output != null ? output.errorMessage() : "Empty image");
            putWithEviction(cacheKey, err);
            return err;
        }

        BufferedImage image = output.image();
        int width = image.getWidth();
        int height = image.getHeight();
        if (width <= 0 || height <= 0) {
            RenderedTexture err = RenderedTexture.error("Invalid image dimensions");
            putWithEviction(cacheKey, err);
            return err;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getTextureManager() == null) {
            return RenderedTexture.error("TextureManager unavailable");
        }

        NativeImage nativeImage = toNativeImage(image);
        int seq = COUNTER.incrementAndGet();
        // 超采样矢量/公式图与高清大图统一开启双线性抗锯齿，原版小像素贴图保持锐利像素边缘
        DynamicTexture texture = DynamicTextureUtil.createDynamicTexture(
                "qm_" + namespaceTag + "_" + seq,
                nativeImage,
                output.scale() > 1.01F || Math.max(width, height) >= 48
        );
        ResourceLocation textureId = ResourceLocation.fromNamespaceAndPath(
                QuestMarkdown.MOD_ID,
                "rendered/" + namespaceTag + "_" + seq
        );
        minecraft.getTextureManager().register(textureId, texture);

        float scale = Math.max(1.0F, output.scale());
        RenderedTexture entry = new RenderedTexture(
                textureId,
                width,
                height,
                width / scale,
                height / scale,
                null
        );
        putWithEviction(cacheKey, entry);

        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0D;
        if (elapsedMs >= 15.0D) {
            QuestMarkdown.LOGGER.info(
                    "Created {} texture {}x{} on render thread in {} ms (fromPreRendered={})",
                    namespaceTag,
                    width,
                    height,
                    String.format(Locale.ROOT, "%.2f", elapsedMs),
                    fromPreRendered
            );
        } else {
            QuestMarkdown.LOGGER.debug(
                    "Created {} texture {}x{} on render thread in {} ms (fromPreRendered={})",
                    namespaceTag,
                    width,
                    height,
                    String.format(Locale.ROOT, "%.2f", elapsedMs),
                    fromPreRendered
            );
        }
        return entry;
    }

    // 委托 HPSlib 将 Java2D BufferedImage（ARGB）转换为 Minecraft NativeImage
    public static NativeImage toNativeImage(BufferedImage image) {
        return DynamicTextureUtil.toNativeImage(image);
    }

    public static synchronized void clearAll() {
        Minecraft minecraft = Minecraft.getInstance();
        for (RenderedTexture entry : CACHE.values()) {
            if (entry.textureId() != null && minecraft != null && minecraft.getTextureManager() != null) {
                minecraft.getTextureManager().release(entry.textureId());
            }
        }
        CACHE.clear();
        PRE_RENDERED.clear();
    }

    public static void clearPreRenderedOnly() {
        PRE_RENDERED.clear();
    }

    private static void putWithEviction(String key, RenderedTexture value) {
        CACHE.put(key, value);
        if (CACHE.size() <= MAX_ENTRIES) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Iterator<Map.Entry<String, RenderedTexture>> it = CACHE.entrySet().iterator();
        while (CACHE.size() > MAX_ENTRIES && it.hasNext()) {
            Map.Entry<String, RenderedTexture> oldest = it.next();
            if (oldest.getValue().textureId() != null && minecraft != null && minecraft.getTextureManager() != null) {
                minecraft.getTextureManager().release(oldest.getValue().textureId());
            }
            it.remove();
        }
    }

    private static String buildCacheKey(String namespaceTag, String sourceKey) {
        return namespaceTag + "|" + sha256Hex(sourceKey);
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
