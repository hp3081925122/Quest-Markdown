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
import net.minecraft.client.gui.font.FontOption;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.providers.FreeTypeUtil;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.freetype.FT_Face;
import org.lwjgl.util.freetype.FreeType;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

// 客户端 Markdown 专用字体管理器：支持后台预读系统 TrueType 字体、共享正文回退字库、95 字符轻量 FontSet 装配与热路径无锁读取
public final class MarkdownFontManager {
    public static final ResourceLocation UNIFORM_FONT_ID = ResourceLocation.withDefaultNamespace("uniform");

    private static final ResourceLocation SMOOTH_BODY_ID = ResourceLocation.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "smooth_body");
    private static final ResourceLocation SMOOTH_BOLD_ID = ResourceLocation.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "smooth_bold");
    private static final ResourceLocation SMOOTH_MONO_ID = ResourceLocation.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "smooth_mono");

    // 仅向 FontSet.reload() 暴露基础可打印 ASCII 码点，避免对中文字库 29,000+ 字形逐个预执行 FT_Load_Glyph 造成首次卡顿
    // 实际渲染汉字与其他 Unicode 字符时，FontSet 会直接按需通过 activeProviders.getGlyph(cp) 懒加载并缓存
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
                    : ResourceLocation.withDefaultNamespace("default");
        }
    }

    // 后台线程预读完成的原生堆外字体缓冲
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

    // 将主字体与正文回退字体封装为单个快速启动 GlyphProvider：
    // 1. FontSet.reload() 仅探测少量 ASCII 码点，彻底消除全字库 29,000+ 字形扫描卡顿；
    // 2. 自动把缺失字形（如等宽字体中的中文）透明回退至正文 TrueTypeGlyphProvider，避免回退层被 selectProviders 剔除；
    // 3. close() 不释放底层共享 provider，由 MarkdownFontManager 统一拥有并在销毁时精确释放一次。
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
            // 极端场景（如纯图标自定义字体不含 ASCII）：采样前 16 个有效码点，保证不被 FontSet.selectProviders 丢弃
            IntOpenHashSet sample = new IntOpenHashSet(16);
            for (int cp : primary.getSupportedGlyphs()) {
                sample.add(cp);
                if (sample.size() >= 16) {
                    break;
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
            // 底层 TrueTypeGlyphProvider 生命周期由 MarkdownFontManager.ownedProviders 统一释放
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

    // 热路径无锁获取当前字体快照，仅在尚未初始化时才进入同步初始化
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

    // 后台线程预读系统字体文件到原生内存，不触碰 OpenGL 与 FreeType，避免首次打开任务节点时的磁盘 IO 阻塞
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

        // 相同路径不重复读盘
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

    // 在渲染线程空闲帧提前装配已预读的字体缓冲，使首次打开任务节点时字体加载耗时归零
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

        // 当现代化 UI（Modern UI）文本引擎已接管原版 Font 时，直接让权给 Modern UI 渲染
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

        // 正文、粗体与等宽仅各自加载 1 份 TrueTypeGlyphProvider，粗体与等宽缺字时直接共享 regularProvider 回退，避免 3 倍内存与重复读盘
        long tRegularStart = System.nanoTime();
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
        double regularMs = (System.nanoTime() - tRegularStart) / 1_000_000.0D;

        long tBoldStart = System.nanoTime();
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
        double boldMs = (System.nanoTime() - tBoldStart) / 1_000_000.0D;

        long tMonoStart = System.nanoTime();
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
        double monoMs = (System.nanoTime() - tMonoStart) / 1_000_000.0D;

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
                "Loaded Quest Markdown smooth fonts in {} ms (preloaded={}, body={} ms, bold={} ms, mono={} ms): body={}, bold={}, mono={}, size={}, oversample={}",
                String.format(Locale.ROOT, "%.2f", elapsedMs),
                usedPreloaded,
                String.format(Locale.ROOT, "%.2f", regularMs),
                String.format(Locale.ROOT, "%.2f", boldMs),
                String.format(Locale.ROOT, "%.2f", monoMs),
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
        List<GlyphProvider.Conditional> providers = new ArrayList<>(2);
        // 显式提供基础空白字符宽度，避免空格与制表符缺失
        providers.add(new GlyphProvider.Conditional(
                new SpaceProvider(Map.of(
                        (int) ' ', Math.max(2.5F, size * 0.30F),
                        (int) '\u3000', size * 0.95F,
                        (int) '\t', Math.max(10.0F, size * 1.2F)
                )),
                FontOption.Filter.ALWAYS_PASS
        ));
        providers.add(new GlyphProvider.Conditional(
                new FastLookupGlyphProvider(primary, fallback),
                FontOption.Filter.ALWAYS_PASS
        ));

        FontSet fontSet = new FontSet(minecraft.getTextureManager(), id);
        fontSet.reload(providers, Set.of());
        return fontSet;
    }

    @Nullable
    private static GlyphProvider createTrueTypeProvider(Path path, ByteBuffer memory, float size, float oversample) {
        FT_Face face = null;
        try {
            synchronized (FreeTypeUtil.LIBRARY_LOCK) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    PointerBuffer pointer = stack.mallocPointer(1);
                    FreeTypeUtil.assertError(
                            FreeType.FT_New_Memory_Face(FreeTypeUtil.getLibrary(), memory, 0L, pointer),
                            "Initializing Quest Markdown font face"
                    );
                    face = FT_Face.create(pointer.get());
                }
                FreeTypeUtil.assertError(
                        FreeType.FT_Select_Charmap(face, FreeType.FT_ENCODING_UNICODE),
                        "Selecting unicode charmap for Quest Markdown font"
                );
                return new TrueTypeGlyphProvider(memory, face, size, oversample, 0.0F, 0.0F, "");
            }
        } catch (Throwable throwable) {
            QuestMarkdown.LOGGER.warn("Failed to initialize TrueType font {}: {}", path, throwable.getMessage());
            if (face != null) {
                synchronized (FreeTypeUtil.LIBRARY_LOCK) {
                    FreeType.FT_Done_Face(face);
                }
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
        // 统一释放底层 TrueTypeGlyphProvider（避免 1.21.1 FontSet.close() 不关闭 provider 导致的堆外内存泄漏）
        for (GlyphProvider provider : ownedProviders) {
            try {
                provider.close();
            } catch (Throwable ignored) {
            }
        }
        ownedProviders.clear();
    }
}
