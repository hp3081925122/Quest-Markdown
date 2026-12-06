package com.quest_markdown.client.markdown;

import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.blaze3d.font.SpaceProvider;
import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import com.mojang.blaze3d.font.UnbakedGlyph;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.config.QuestMarkdownClientConfig;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.ints.IntSets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.font.FontOption;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.GlyphStitcher;
import net.minecraft.client.gui.font.glyphs.EffectGlyph;
import net.minecraft.client.gui.font.providers.FreeTypeUtil;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.resources.Identifier;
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

// 客户端 Markdown 专用字体管理器（26.1.2 NeoForge）：支持后台预读、共享正文回退、95 字符轻量 FontSet 装配与热路径无锁读取
public final class MarkdownFontManager {
    public static final Identifier UNIFORM_FONT_ID = Identifier.withDefaultNamespace("uniform");

    private static final Identifier SMOOTH_BODY_ID = Identifier.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "smooth_body");
    private static final Identifier SMOOTH_BOLD_ID = Identifier.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "smooth_bold");
    private static final Identifier SMOOTH_MONO_ID = Identifier.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "smooth_mono");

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

        public Identifier activeVanillaFontId() {
            return mode == QuestMarkdownClientConfig.FontMode.MINECRAFT_UNIFORM
                    ? UNIFORM_FONT_ID
                    : Identifier.withDefaultNamespace("default");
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
        public UnbakedGlyph getGlyph(int codepoint) {
            UnbakedGlyph glyph = primary.getGlyph(codepoint);
            if (glyph != null) {
                return glyph;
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

    public static Identifier activeVanillaFontId() {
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
        Font smoothBodyFont = createFont(bodyFontSet);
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
                    smoothBoldFont = createFont(boldFontSet);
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
                    smoothMonoFont = createFont(monoFontSet);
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

    private static Font createFont(FontSet fontSet) {
        return new Font(new Font.Provider() {
            @Override
            public GlyphSource glyphs(FontDescription description) {
                return fontSet.source(false);
            }

            @Override
            public EffectGlyph effect() {
                return fontSet.whiteGlyph();
            }
        });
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
            Identifier id,
            GlyphProvider primary,
            @Nullable GlyphProvider fallback,
            float size
    ) {
        List<GlyphProvider.Conditional> providers = new ArrayList<>(2);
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

        FontSet fontSet = new FontSet(new GlyphStitcher(minecraft.getTextureManager(), id));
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
        for (GlyphProvider provider : ownedProviders) {
            try {
                provider.close();
            } catch (Throwable ignored) {
            }
        }
        ownedProviders.clear();
    }
}
