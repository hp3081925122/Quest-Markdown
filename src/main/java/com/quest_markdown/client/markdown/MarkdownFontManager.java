package com.quest_markdown.client.markdown;

import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.blaze3d.font.SpaceProvider;
import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.config.QuestMarkdownClientConfig;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.ints.IntSets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.stb.STBTTFontinfo;
import org.lwjgl.stb.STBTruetype;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// 客户端 Markdown 专用字体管理器（1.20.1 STB TrueType 版）：支持后台预读、共享正文回退、95 字符轻量 FontSet 装配与热路径无锁读取
public final class MarkdownFontManager {
    public static final ResourceLocation UNIFORM_FONT_ID = new ResourceLocation("minecraft", "uniform");

    private static final ResourceLocation SMOOTH_BODY_ID = new ResourceLocation(QuestMarkdown.MOD_ID, "smooth_body");
    private static final ResourceLocation SMOOTH_BOLD_ID = new ResourceLocation(QuestMarkdown.MOD_ID, "smooth_bold");
    private static final ResourceLocation SMOOTH_MONO_ID = new ResourceLocation(QuestMarkdown.MOD_ID, "smooth_mono");

    // 仅向 1.20.1 FontSet.reload() 暴露基础可打印 ASCII 码点，避免对 0..65535 全部码点执行 3 轮共 196,605 次 STB 扫描
    private static final IntSet PROBE_ASCII_CODEPOINTS = buildAsciiProbeSet();

    private static final List<String> REGULAR_CANDIDATES = List.of(
            "C:/Windows/Fonts/msyh.ttc",
            "C:/Windows/Fonts/msyh.ttf",
            "C:/Windows/Fonts/simhei.ttf",
            "C:/Windows/Fonts/segoeui.ttf",
            "C:/Windows/Fonts/arial.ttf",
            "/System/Library/Fonts/PingFang.ttc",
            "/System/Library/Fonts/Hiragino Sans GB.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
    );

    private static final List<String> BOLD_CANDIDATES = List.of(
            "C:/Windows/Fonts/msyhbd.ttc",
            "C:/Windows/Fonts/msyhbd.ttf",
            "C:/Windows/Fonts/segoeuib.ttf",
            "C:/Windows/Fonts/arialbd.ttf",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc",
            "/usr/share/fonts/noto-cjk/NotoSansCJK-Bold.ttc",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
    );

    private static final List<String> MONO_CANDIDATES = List.of(
            "C:/Windows/Fonts/consola.ttf",
            "C:/Windows/Fonts/cascadiamono.ttf",
            "C:/Windows/Fonts/lucon.ttf",
            "/System/Library/Fonts/Menlo.ttc",
            "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf",
            "/usr/share/fonts/truetype/liberation/LiberationMono-Regular.ttf"
    );

    // 不可变热路径字体快照，供每帧文本渲染无锁读取
    public record FontSnapshot(
            String signature,
            QuestMarkdownClientConfig.FontMode mode,
            boolean modernUiActive,
            boolean smoothActive,
            boolean hasDedicatedBold,
            @Nullable Font smoothBodyFont,
            @Nullable Font smoothBoldFont,
            @Nullable Font smoothMonoFont
    ) {
        public Font bodyFont() {
            return smoothActive && smoothBodyFont != null ? smoothBodyFont : Minecraft.getInstance().font;
        }

        public Font boldFont() {
            return smoothActive && smoothBoldFont != null ? smoothBoldFont : bodyFont();
        }

        public Font monoFont() {
            return smoothActive && smoothMonoFont != null ? smoothMonoFont : bodyFont();
        }

        public ResourceLocation activeVanillaFontId() {
            return mode == QuestMarkdownClientConfig.FontMode.MINECRAFT_UNIFORM
                    ? UNIFORM_FONT_ID
                    : new ResourceLocation("minecraft", "default");
        }
    }

    private static final class PreloadedFontBytes {
        final String signature;
        final float fontSize;
        final float oversample;
        final Path regularPath;
        ByteBuffer regularBuffer;
        @Nullable
        final Path boldPath;
        @Nullable
        ByteBuffer boldBuffer;
        @Nullable
        final Path monoPath;
        @Nullable
        ByteBuffer monoBuffer;

        PreloadedFontBytes(
                String signature,
                float fontSize,
                float oversample,
                Path regularPath,
                ByteBuffer regularBuffer,
                @Nullable Path boldPath,
                @Nullable ByteBuffer boldBuffer,
                @Nullable Path monoPath,
                @Nullable ByteBuffer monoBuffer
        ) {
            this.signature = signature;
            this.fontSize = fontSize;
            this.oversample = oversample;
            this.regularPath = regularPath;
            this.regularBuffer = regularBuffer;
            this.boldPath = boldPath;
            this.boldBuffer = boldBuffer;
            this.monoPath = monoPath;
            this.monoBuffer = monoBuffer;
        }

        void releaseUnused() {
            if (regularBuffer != null) {
                MemoryUtil.memFree(regularBuffer);
                regularBuffer = null;
            }
            if (boldBuffer != null) {
                MemoryUtil.memFree(boldBuffer);
                boldBuffer = null;
            }
            if (monoBuffer != null) {
                MemoryUtil.memFree(monoBuffer);
                monoBuffer = null;
            }
        }
    }

    // 合并主字体与回退字体并仅向 FontSet.reload() 暴露轻量 ASCII 探针集，彻底消除 1.20.1 65535 码点全量扫描卡顿
    private static final class FastLookupGlyphProvider implements GlyphProvider {
        private final GlyphProvider primary;
        @Nullable
        private final GlyphProvider fallback;
        private final IntSet probeGlyphs;

        FastLookupGlyphProvider(GlyphProvider primary, @Nullable GlyphProvider fallback) {
            this.primary = primary;
            this.fallback = fallback;
            this.probeGlyphs = selectProbeGlyphs(primary, fallback);
        }

        private static IntSet selectProbeGlyphs(GlyphProvider primary, @Nullable GlyphProvider fallback) {
            if (primary.getGlyph('A') != null || primary.getGlyph('0') != null
                    || (fallback != null && (fallback.getGlyph('A') != null || fallback.getGlyph('0') != null))) {
                return PROBE_ASCII_CODEPOINTS;
            }
            IntOpenHashSet sample = new IntOpenHashSet(16);
            for (int cp = 32; cp < 65535 && sample.size() < 16; cp++) {
                if (primary.getGlyph(cp) != null) {
                    sample.add(cp);
                }
            }
            return sample.isEmpty() ? PROBE_ASCII_CODEPOINTS : IntSets.unmodifiable(sample);
        }

        @Nullable
        @Override
        public GlyphInfo getGlyph(int codepoint) {
            GlyphInfo info = primary.getGlyph(codepoint);
            if (info != null) {
                return info;
            }
            return fallback != null ? fallback.getGlyph(codepoint) : null;
        }

        @Override
        public IntSet getSupportedGlyphs() {
            return probeGlyphs;
        }

        @Override
        public void close() {
            // 1.20.1 FontSet.close() 会回调 provider.close()，此处置空并交由 ownedProviders 统一安全释放，防止共享字库重复释放
        }
    }

    private static volatile FontSnapshot activeSnapshot;
    private static volatile boolean modernUiChecked = false;
    private static volatile boolean modernUiTextEngineActive = false;

    private static final Object PRELOAD_LOCK = new Object();
    @Nullable
    private static PreloadedFontBytes preloadedBytes;

    private static FontSet bodyFontSet;
    private static FontSet boldFontSet;
    private static FontSet monoFontSet;
    private static final List<GlyphProvider> ownedProviders = new ArrayList<>();

    private MarkdownFontManager() {
    }

    private static IntSet buildAsciiProbeSet() {
        IntOpenHashSet set = new IntOpenHashSet(95);
        for (int cp = 32; cp <= 126; cp++) {
            set.add(cp);
        }
        return IntSets.unmodifiable(set);
    }

    public static QuestMarkdownClientConfig.FontMode mode() {
        return QuestMarkdownClientConfig.FONT_MODE.get();
    }

    public static boolean isModernUiTextEngineActive() {
        if (modernUiChecked) {
            return modernUiTextEngineActive;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.font == null) {
            return detectModernUiModStatic();
        }
        boolean detected = detectModernUiTextEngine(minecraft.font);
        modernUiTextEngineActive = detected;
        modernUiChecked = true;
        return detected;
    }

    private static boolean detectModernUiTextEngine(Font font) {
        try {
            Object splitter = font.getSplitter();
            if (splitter != null && "icyllis.modernui.mc.text.ModernStringSplitter".equals(splitter.getClass().getName())) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return detectModernUiModStatic();
    }

    private static boolean detectModernUiModStatic() {
        try {
            Class<?> modernUiMod = Class.forName("icyllis.modernui.mc.ModernUIMod");
            Object enabled = modernUiMod.getMethod("isTextEngineEnabled").invoke(null);
            if (Boolean.TRUE.equals(enabled)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean isLoadedForCurrentConfig() {
        FontSnapshot snap = activeSnapshot;
        return snap != null && QuestMarkdownClientConfig.SPEC.isLoaded() && snap.signature().equals(buildConfigSignature());
    }

    public static FontSnapshot snapshot() {
        FontSnapshot snap = activeSnapshot;
        if (snap != null) {
            return snap;
        }
        return ensureLoaded();
    }

    public static String currentSignature() {
        return snapshot().signature();
    }

    public static boolean isSmoothActive() {
        return snapshot().smoothActive();
    }

    public static boolean hasDedicatedBoldFont() {
        return snapshot().hasDedicatedBold();
    }

    public static Font bodyFont() {
        return snapshot().bodyFont();
    }

    public static Font boldFont() {
        return snapshot().boldFont();
    }

    public static Font monoFont() {
        return snapshot().monoFont();
    }

    public static ResourceLocation activeVanillaFontId() {
        return snapshot().activeVanillaFontId();
    }

    public static boolean preloadFontBytesAsync(String trigger) {
        if (!QuestMarkdownClientConfig.SPEC.isLoaded()) {
            return false;
        }
        if (isModernUiTextEngineActive() || mode() != QuestMarkdownClientConfig.FontMode.SMOOTH_SYSTEM) {
            return false;
        }
        String signature = buildConfigSignature();
        FontSnapshot current = activeSnapshot;
        if (current != null && signature.equals(current.signature())) {
            return false;
        }
        synchronized (PRELOAD_LOCK) {
            if (preloadedBytes != null && signature.equals(preloadedBytes.signature)) {
                return true;
            }
        }

        long startNs = System.nanoTime();
        float fontSize = QuestMarkdownClientConfig.SMOOTH_FONT_SIZE.get().floatValue();
        float oversample = QuestMarkdownClientConfig.SMOOTH_FONT_OVERSAMPLE.get().floatValue();
        Path regularPath = resolveFontPath(QuestMarkdownClientConfig.CUSTOM_FONT_PATH.get(), REGULAR_CANDIDATES);
        if (regularPath == null) {
            return false;
        }
        Path boldPath = resolveFontPath(QuestMarkdownClientConfig.CUSTOM_BOLD_FONT_PATH.get(), BOLD_CANDIDATES);
        Path monoPath = resolveFontPath(QuestMarkdownClientConfig.CUSTOM_MONO_FONT_PATH.get(), MONO_CANDIDATES);

        if (boldPath != null && boldPath.equals(regularPath)) {
            boldPath = null;
        }
        if (monoPath != null && (monoPath.equals(regularPath) || monoPath.equals(boldPath))) {
            monoPath = null;
        }

        ByteBuffer regularBuf = readFileToNativeBuffer(regularPath);
        if (regularBuf == null) {
            return false;
        }
        ByteBuffer boldBuf = boldPath != null ? readFileToNativeBuffer(boldPath) : null;
        ByteBuffer monoBuf = monoPath != null ? readFileToNativeBuffer(monoPath) : null;

        long totalBytes = regularBuf.remaining()
                + (boldBuf != null ? boldBuf.remaining() : 0L)
                + (monoBuf != null ? monoBuf.remaining() : 0L);

        PreloadedFontBytes ready = new PreloadedFontBytes(
                signature,
                fontSize,
                oversample,
                regularPath,
                regularBuf,
                boldBuf != null ? boldPath : null,
                boldBuf,
                monoBuf != null ? monoPath : null,
                monoBuf
        );

        synchronized (PRELOAD_LOCK) {
            FontSnapshot snapAfterRead = activeSnapshot;
            if (snapAfterRead != null && signature.equals(snapAfterRead.signature())) {
                ready.releaseUnused();
                return false;
            }
            if (preloadedBytes != null) {
                preloadedBytes.releaseUnused();
            }
            preloadedBytes = ready;
        }

        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0D;
        QuestMarkdown.LOGGER.info(
                "Preloaded Quest Markdown font files on background thread (trigger={}, bytes={} KB, time={} ms: body={}, bold={}, mono={})",
                trigger,
                totalBytes / 1024L,
                String.format(Locale.ROOT, "%.2f", elapsedMs),
                regularPath.getFileName(),
                boldPath != null ? boldPath.getFileName() : "none",
                monoPath != null ? monoPath.getFileName() : "none"
        );
        return true;
    }

    public static void applyPreloadedIfReady() {
        if (!QuestMarkdownClientConfig.SPEC.isLoaded()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getTextureManager() == null || minecraft.font == null) {
            return;
        }
        if (isLoadedForCurrentConfig()) {
            return;
        }
        ensureLoaded();
    }

    public static synchronized void invalidate() {
        closeFontSets();
        releasePendingPreloaded();
        activeSnapshot = null;
        modernUiChecked = false;
        modernUiTextEngineActive = false;
    }

    private static synchronized FontSnapshot ensureLoaded() {
        String signature = buildConfigSignature();
        FontSnapshot existing = activeSnapshot;
        if (existing != null && signature.equals(existing.signature())) {
            return existing;
        }

        long totalStartNs = System.nanoTime();
        closeFontSets();

        QuestMarkdownClientConfig.FontMode currentMode = mode();
        boolean modernUi = isModernUiTextEngineActive();

        if (modernUi) {
            releasePendingPreloaded();
            QuestMarkdown.LOGGER.info("Detected Modern UI text engine; delegating Quest Markdown text rendering to Modern UI");
            FontSnapshot snap = new FontSnapshot(signature, currentMode, true, false, false, null, null, null);
            activeSnapshot = snap;
            return snap;
        }

        if (currentMode != QuestMarkdownClientConfig.FontMode.SMOOTH_SYSTEM) {
            releasePendingPreloaded();
            FontSnapshot snap = new FontSnapshot(signature, currentMode, false, false, false, null, null, null);
            activeSnapshot = snap;
            return snap;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getTextureManager() == null) {
            return new FontSnapshot("", currentMode, false, false, false, null, null, null);
        }

        PreloadedFontBytes preloaded = takeMatchingPreloaded(signature);
        boolean usedPreloaded = preloaded != null;

        float fontSize = usedPreloaded ? preloaded.fontSize : QuestMarkdownClientConfig.SMOOTH_FONT_SIZE.get().floatValue();
        float oversample = usedPreloaded ? preloaded.oversample : QuestMarkdownClientConfig.SMOOTH_FONT_OVERSAMPLE.get().floatValue();

        Path regularPath;
        ByteBuffer regularBuf;
        Path boldPath;
        ByteBuffer boldBuf;
        Path monoPath;
        ByteBuffer monoBuf;

        if (usedPreloaded) {
            regularPath = preloaded.regularPath;
            regularBuf = preloaded.regularBuffer;
            preloaded.regularBuffer = null;
            boldPath = preloaded.boldPath;
            boldBuf = preloaded.boldBuffer;
            preloaded.boldBuffer = null;
            monoPath = preloaded.monoPath;
            monoBuf = preloaded.monoBuffer;
            preloaded.monoBuffer = null;
            preloaded.releaseUnused();
        } else {
            regularPath = resolveFontPath(QuestMarkdownClientConfig.CUSTOM_FONT_PATH.get(), REGULAR_CANDIDATES);
            if (regularPath == null) {
                QuestMarkdown.LOGGER.warn("No system TrueType font found; falling back to Minecraft default font for Quest Markdown");
                FontSnapshot snap = new FontSnapshot(signature, currentMode, false, false, false, null, null, null);
                activeSnapshot = snap;
                return snap;
            }
            boldPath = resolveFontPath(QuestMarkdownClientConfig.CUSTOM_BOLD_FONT_PATH.get(), BOLD_CANDIDATES);
            if (boldPath != null && boldPath.equals(regularPath)) {
                boldPath = null;
            }
            monoPath = resolveFontPath(QuestMarkdownClientConfig.CUSTOM_MONO_FONT_PATH.get(), MONO_CANDIDATES);
            if (monoPath != null && (monoPath.equals(regularPath) || monoPath.equals(boldPath))) {
                monoPath = null;
            }
            regularBuf = readFileToNativeBuffer(regularPath);
            boldBuf = boldPath != null ? readFileToNativeBuffer(boldPath) : null;
            monoBuf = monoPath != null ? readFileToNativeBuffer(monoPath) : null;
        }

        GlyphProvider regularProvider = regularBuf != null ? createTrueTypeProvider(regularPath, regularBuf, fontSize, oversample) : null;
        if (regularProvider == null) {
            if (boldBuf != null) {
                MemoryUtil.memFree(boldBuf);
            }
            if (monoBuf != null) {
                MemoryUtil.memFree(monoBuf);
            }
            FontSnapshot snap = new FontSnapshot(signature, currentMode, false, false, false, null, null, null);
            activeSnapshot = snap;
            return snap;
        }
        ownedProviders.add(regularProvider);

        bodyFontSet = createFontSet(minecraft, SMOOTH_BODY_ID, regularProvider, null, fontSize);
        if (bodyFontSet == null) {
            if (boldBuf != null) {
                MemoryUtil.memFree(boldBuf);
            }
            if (monoBuf != null) {
                MemoryUtil.memFree(monoBuf);
            }
            closeFontSets();
            FontSnapshot snap = new FontSnapshot(signature, currentMode, false, false, false, null, null, null);
            activeSnapshot = snap;
            return snap;
        }
        Font smoothBodyFont = new Font(id -> bodyFontSet, false);

        Font smoothBoldFont = smoothBodyFont;
        boolean hasDedicatedBoldFace = false;
        if (boldBuf != null && boldPath != null) {
            GlyphProvider boldProvider = createTrueTypeProvider(boldPath, boldBuf, fontSize, oversample);
            if (boldProvider != null) {
                ownedProviders.add(boldProvider);
                boldFontSet = createFontSet(minecraft, SMOOTH_BOLD_ID, boldProvider, regularProvider, fontSize);
                if (boldFontSet != null) {
                    smoothBoldFont = new Font(id -> boldFontSet, false);
                    hasDedicatedBoldFace = true;
                }
            }
        }

        Font smoothMonoFont = smoothBodyFont;
        if (monoBuf != null && monoPath != null) {
            GlyphProvider monoProvider = createTrueTypeProvider(monoPath, monoBuf, fontSize * 0.94F, oversample);
            if (monoProvider != null) {
                ownedProviders.add(monoProvider);
                monoFontSet = createFontSet(minecraft, SMOOTH_MONO_ID, monoProvider, regularProvider, fontSize * 0.94F);
                if (monoFontSet != null) {
                    smoothMonoFont = new Font(id -> monoFontSet, false);
                }
            }
        }

        FontSnapshot snap = new FontSnapshot(
                signature,
                currentMode,
                false,
                true,
                hasDedicatedBoldFace,
                smoothBodyFont,
                smoothBoldFont,
                smoothMonoFont
        );
        activeSnapshot = snap;

        double elapsedMs = (System.nanoTime() - totalStartNs) / 1_000_000.0D;
        QuestMarkdown.LOGGER.info(
                "Loaded Quest Markdown smooth fonts in {} ms (preloaded={}): body={}, bold={}, mono={}, size={}, oversample={}",
                String.format(Locale.ROOT, "%.2f", elapsedMs),
                usedPreloaded,
                regularPath.getFileName(),
                hasDedicatedBoldFace && boldPath != null ? boldPath.getFileName() : "fallback",
                monoFontSet != null && monoPath != null ? monoPath.getFileName() : "fallback",
                fontSize,
                oversample
        );
        return snap;
    }

    @Nullable
    private static PreloadedFontBytes takeMatchingPreloaded(String signature) {
        synchronized (PRELOAD_LOCK) {
            if (preloadedBytes == null) {
                return null;
            }
            PreloadedFontBytes current = preloadedBytes;
            preloadedBytes = null;
            if (signature.equals(current.signature)) {
                return current;
            }
            current.releaseUnused();
            return null;
        }
    }

    private static void releasePendingPreloaded() {
        synchronized (PRELOAD_LOCK) {
            if (preloadedBytes != null) {
                preloadedBytes.releaseUnused();
                preloadedBytes = null;
            }
        }
    }

    @Nullable
    private static ByteBuffer readFileToNativeBuffer(Path path) {
        ByteBuffer buffer = null;
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            long sizeLong = channel.size();
            if (sizeLong <= 0L || sizeLong > Integer.MAX_VALUE - 8L) {
                QuestMarkdown.LOGGER.warn("Invalid TrueType font file size {} for {}", sizeLong, path);
                return null;
            }
            int size = (int) sizeLong;
            buffer = MemoryUtil.memAlloc(size);
            while (buffer.hasRemaining()) {
                int read = channel.read(buffer);
                if (read < 0) {
                    break;
                }
            }
            buffer.flip();
            return buffer;
        } catch (Throwable throwable) {
            QuestMarkdown.LOGGER.warn("Failed to read TrueType font file {}: {}", path, throwable.getMessage());
            if (buffer != null) {
                MemoryUtil.memFree(buffer);
            }
            return null;
        }
    }

    @Nullable
    private static FontSet createFontSet(
            Minecraft minecraft,
            ResourceLocation id,
            GlyphProvider primary,
            @Nullable GlyphProvider fallback,
            float size
    ) {
        List<GlyphProvider> providers = new ArrayList<>(2);
        providers.add(new SpaceProvider(Map.of(
                (int) ' ', Math.max(2.5F, size * 0.30F),
                (int) '\u3000', size * 0.95F,
                (int) '\t', Math.max(10.0F, size * 1.2F)
        )));
        providers.add(new FastLookupGlyphProvider(primary, fallback));

        FontSet fontSet = new FontSet(minecraft.getTextureManager(), id);
        fontSet.reload(providers);
        return fontSet;
    }

    @Nullable
    private static GlyphProvider createTrueTypeProvider(Path path, ByteBuffer memory, float size, float oversample) {
        STBTTFontinfo fontInfo = null;
        try {
            fontInfo = STBTTFontinfo.malloc();
            // 显式获取 TTC 字体集的首个字体偏移量，使 msyh.ttc / msyhbd.ttc 在 1.20.1 STB TrueType 下也能正常加载
            int fontOffset = STBTruetype.stbtt_GetFontOffsetForIndex(memory, 0);
            if (fontOffset < 0 || !STBTruetype.stbtt_InitFont(fontInfo, memory, fontOffset)) {
                throw new IllegalStateException("Invalid TrueType font or TTC collection: " + path);
            }
            return new TrueTypeGlyphProvider(memory, fontInfo, size, oversample, 0.0F, 0.0F, "");
        } catch (Throwable throwable) {
            QuestMarkdown.LOGGER.warn("Failed to initialize TrueType font {}: {}", path, throwable.getMessage());
            if (fontInfo != null) {
                fontInfo.free();
            }
            MemoryUtil.memFree(memory);
            return null;
        }
    }

    @Nullable
    private static Path resolveFontPath(String configured, List<String> fallbacks) {
        if (configured != null && !configured.isBlank()) {
            Path custom = Path.of(configured.trim());
            Path resolved = custom.isAbsolute() ? custom : FMLPaths.GAMEDIR.get().resolve(custom);
            if (Files.isRegularFile(resolved)) {
                return resolved.toAbsolutePath().normalize();
            }
            QuestMarkdown.LOGGER.warn("Configured Quest Markdown font file not found: {}", resolved);
        }
        for (String candidate : fallbacks) {
            Path path = Path.of(candidate);
            if (Files.isRegularFile(path)) {
                return path;
            }
        }
        return null;
    }

    private static String buildConfigSignature() {
        return mode().name()
                + "|" + QuestMarkdownClientConfig.CUSTOM_FONT_PATH.get()
                + "|" + QuestMarkdownClientConfig.CUSTOM_BOLD_FONT_PATH.get()
                + "|" + QuestMarkdownClientConfig.CUSTOM_MONO_FONT_PATH.get()
                + "|" + QuestMarkdownClientConfig.SMOOTH_FONT_SIZE.get()
                + "|" + QuestMarkdownClientConfig.SMOOTH_FONT_OVERSAMPLE.get();
    }

    private static void closeFontSets() {
        if (bodyFontSet != null) {
            bodyFontSet.close();
            bodyFontSet = null;
        }
        if (boldFontSet != null) {
            boldFontSet.close();
            boldFontSet = null;
        }
        if (monoFontSet != null) {
            monoFontSet.close();
            monoFontSet = null;
        }
        for (GlyphProvider provider : ownedProviders) {
            try {
                provider.close();
            } catch (Throwable ignored) {
            }
        }
        ownedProviders.clear();
    }
}
