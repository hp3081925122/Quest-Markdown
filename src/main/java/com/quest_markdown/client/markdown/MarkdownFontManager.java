package com.quest_markdown.client.markdown;

import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.blaze3d.font.SpaceProvider;
import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import com.mojang.blaze3d.platform.TextureUtil;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.config.QuestMarkdownClientConfig;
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
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.freetype.FT_Face;
import org.lwjgl.util.freetype.FreeType;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 客户端 Markdown 专用字体管理器：支持按需加载系统高清 TrueType 字体（正文 / 独立粗体 / 等宽代码）
public final class MarkdownFontManager {
    public static final Identifier UNIFORM_FONT_ID = Identifier.withDefaultNamespace("uniform");

    private static final Identifier SMOOTH_BODY_ID = Identifier.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "smooth_body");
    private static final Identifier SMOOTH_BOLD_ID = Identifier.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "smooth_bold");
    private static final Identifier SMOOTH_MONO_ID = Identifier.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "smooth_mono");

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

    private static boolean initialized = false;
    private static String lastSignature = "";
    private static boolean modernUiChecked = false;
    private static boolean modernUiTextEngineActive = false;

    private static FontSet bodyFontSet;
    private static FontSet boldFontSet;
    private static FontSet monoFontSet;

    private static Font smoothBodyFont;
    private static Font smoothBoldFont;
    private static Font smoothMonoFont;
    private static boolean hasDedicatedBoldFace = false;

    private MarkdownFontManager() {
    }

    public static QuestMarkdownClientConfig.FontMode mode() {
        return QuestMarkdownClientConfig.FONT_MODE.get();
    }

    public static boolean isModernUiTextEngineActive() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.font == null) {
            return false;
        }
        if (!modernUiChecked) {
            modernUiChecked = true;
            modernUiTextEngineActive = detectModernUiTextEngine(minecraft.font);
        }
        return modernUiTextEngineActive;
    }

    private static boolean detectModernUiTextEngine(Font font) {
        try {
            Object splitter = font.getSplitter();
            if (splitter != null && "icyllis.modernui.mc.text.ModernStringSplitter".equals(splitter.getClass().getName())) {
                return true;
            }
        } catch (Throwable ignored) {
        }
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

    public static boolean isSmoothActive() {
        ensureLoaded();
        return mode() == QuestMarkdownClientConfig.FontMode.SMOOTH_SYSTEM && smoothBodyFont != null;
    }

    public static boolean hasDedicatedBoldFont() {
        ensureLoaded();
        return isSmoothActive() && hasDedicatedBoldFace && smoothBoldFont != null;
    }

    public static Font bodyFont() {
        ensureLoaded();
        if (isSmoothActive()) {
            return smoothBodyFont;
        }
        return Minecraft.getInstance().font;
    }

    public static Font boldFont() {
        ensureLoaded();
        if (isSmoothActive() && smoothBoldFont != null) {
            return smoothBoldFont;
        }
        return bodyFont();
    }

    public static Font monoFont() {
        ensureLoaded();
        if (isSmoothActive() && smoothMonoFont != null) {
            return smoothMonoFont;
        }
        return bodyFont();
    }

    public static Identifier activeVanillaFontId() {
        return mode() == QuestMarkdownClientConfig.FontMode.MINECRAFT_UNIFORM
                ? UNIFORM_FONT_ID
                : Identifier.withDefaultNamespace("default");
    }

    public static synchronized void invalidate() {
        closeFontSets();
        initialized = false;
        lastSignature = "";
        modernUiChecked = false;
        modernUiTextEngineActive = false;
    }

    private static synchronized void ensureLoaded() {
        String signature = buildConfigSignature();
        if (initialized && signature.equals(lastSignature)) {
            return;
        }
        closeFontSets();
        initialized = true;
        lastSignature = signature;

        // 当现代化 UI（Modern UI）文本引擎已接管原版 Font 时，直接让权给 Modern UI 渲染，避免加载无用字库并保留真粗体与 SDF 缩放
        if (isModernUiTextEngineActive()) {
            QuestMarkdown.LOGGER.info("Detected Modern UI text engine; delegating Quest Markdown text rendering to Modern UI");
            return;
        }

        if (mode() != QuestMarkdownClientConfig.FontMode.SMOOTH_SYSTEM) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getTextureManager() == null) {
            initialized = false;
            return;
        }

        float fontSize = QuestMarkdownClientConfig.SMOOTH_FONT_SIZE.get().floatValue();
        float oversample = QuestMarkdownClientConfig.SMOOTH_FONT_OVERSAMPLE.get().floatValue();

        Path regularPath = resolveFontPath(QuestMarkdownClientConfig.CUSTOM_FONT_PATH.get(), REGULAR_CANDIDATES);
        if (regularPath == null) {
            QuestMarkdown.LOGGER.warn("No system TrueType font found; falling back to Minecraft default font for Quest Markdown");
            return;
        }
        Path boldPath = resolveFontPath(QuestMarkdownClientConfig.CUSTOM_BOLD_FONT_PATH.get(), BOLD_CANDIDATES);
        Path monoPath = resolveFontPath(QuestMarkdownClientConfig.CUSTOM_MONO_FONT_PATH.get(), MONO_CANDIDATES);

        bodyFontSet = createFontSet(minecraft, SMOOTH_BODY_ID, List.of(regularPath), fontSize, oversample);
        if (bodyFontSet == null) {
            return;
        }
        smoothBodyFont = createFont(bodyFontSet);

        if (boldPath != null) {
            List<Path> boldChain = new ArrayList<>();
            boldChain.add(boldPath);
            if (!boldPath.equals(regularPath)) {
                boldChain.add(regularPath);
            }
            boldFontSet = createFontSet(minecraft, SMOOTH_BOLD_ID, boldChain, fontSize, oversample);
            if (boldFontSet != null) {
                smoothBoldFont = createFont(boldFontSet);
                hasDedicatedBoldFace = true;
            }
        }
        if (smoothBoldFont == null) {
            smoothBoldFont = smoothBodyFont;
            hasDedicatedBoldFace = false;
        }

        if (monoPath != null) {
            List<Path> monoChain = new ArrayList<>();
            monoChain.add(monoPath);
            if (!monoPath.equals(regularPath)) {
                monoChain.add(regularPath);
            }
            monoFontSet = createFontSet(minecraft, SMOOTH_MONO_ID, monoChain, fontSize * 0.94F, oversample);
            if (monoFontSet != null) {
                smoothMonoFont = createFont(monoFontSet);
            }
        }
        if (smoothMonoFont == null) {
            smoothMonoFont = smoothBodyFont;
        }

        QuestMarkdown.LOGGER.info(
                "Loaded Quest Markdown smooth fonts: body={}, bold={}, mono={}, size={}, oversample={}",
                regularPath.getFileName(),
                boldPath != null ? boldPath.getFileName() : "fallback",
                monoPath != null ? monoPath.getFileName() : "fallback",
                fontSize,
                oversample
        );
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

    private static FontSet createFontSet(
            Minecraft minecraft,
            Identifier id,
            List<Path> fontPaths,
            float size,
            float oversample
    ) {
        List<GlyphProvider.Conditional> providers = new ArrayList<>();
        // 显式提供基础空白字符宽度，避免空格与制表符缺失
        providers.add(new GlyphProvider.Conditional(
                new SpaceProvider(Map.of(
                        (int) ' ', Math.max(2.5F, size * 0.30F),
                        (int) '\u3000', size * 0.95F,
                        (int) '\t', Math.max(10.0F, size * 1.2F)
                )),
                FontOption.Filter.ALWAYS_PASS
        ));

        int loaded = 0;
        for (Path path : fontPaths) {
            GlyphProvider provider = loadTrueTypeProvider(path, size, oversample);
            if (provider != null) {
                providers.add(new GlyphProvider.Conditional(provider, FontOption.Filter.ALWAYS_PASS));
                loaded++;
            }
        }
        if (loaded == 0) {
            providers.forEach(GlyphProvider.Conditional::close);
            return null;
        }

        FontSet fontSet = new FontSet(new GlyphStitcher(minecraft.getTextureManager(), id));
        fontSet.reload(providers, Set.of());
        return fontSet;
    }

    private static GlyphProvider loadTrueTypeProvider(Path path, float size, float oversample) {
        ByteBuffer memory = null;
        FT_Face face = null;
        try (InputStream stream = Files.newInputStream(path)) {
            memory = TextureUtil.readResource(stream);
            // 26.1.2 中 TextureUtil.readResource 内部已执行 flip()，仅在未 flip 时才翻转，避免 limit 归零
            if (memory.position() > 0) {
                memory.flip();
            }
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
            QuestMarkdown.LOGGER.warn("Failed to load TrueType font {}: {}", path, throwable.getMessage());
            if (face != null) {
                synchronized (FreeTypeUtil.LIBRARY_LOCK) {
                    FreeType.FT_Done_Face(face);
                }
            }
            if (memory != null) {
                MemoryUtil.memFree(memory);
            }
            return null;
        }
    }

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
        smoothBodyFont = null;
        smoothBoldFont = null;
        smoothMonoFont = null;
        hasDedicatedBoldFace = false;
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
    }
}
