package com.quest_markdown.client.markdown;

import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.blaze3d.font.SpaceProvider;
import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import com.mojang.blaze3d.platform.TextureUtil;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.config.QuestMarkdownClientConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.loading.FMLPaths;
import org.lwjgl.stb.STBTTFontinfo;
import org.lwjgl.stb.STBTruetype;
import org.lwjgl.system.MemoryUtil;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// 客户端 Markdown 专用字体管理器（1.20.1 STB TrueType 版）：支持按需加载系统高清 TrueType 字体及 .ttc 字体集合（正文 / 独立粗体 / 等宽代码）
public final class MarkdownFontManager {
    public static final ResourceLocation UNIFORM_FONT_ID = new ResourceLocation("minecraft", "uniform");

    private static final ResourceLocation SMOOTH_BODY_ID = new ResourceLocation(QuestMarkdown.MOD_ID, "smooth_body");
    private static final ResourceLocation SMOOTH_BOLD_ID = new ResourceLocation(QuestMarkdown.MOD_ID, "smooth_bold");
    private static final ResourceLocation SMOOTH_MONO_ID = new ResourceLocation(QuestMarkdown.MOD_ID, "smooth_mono");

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

    public static ResourceLocation activeVanillaFontId() {
        return mode() == QuestMarkdownClientConfig.FontMode.MINECRAFT_UNIFORM
                ? UNIFORM_FONT_ID
                : new ResourceLocation("minecraft", "default");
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
        smoothBodyFont = new Font(id -> bodyFontSet, false);

        if (boldPath != null) {
            List<Path> boldChain = new ArrayList<>();
            boldChain.add(boldPath);
            if (!boldPath.equals(regularPath)) {
                boldChain.add(regularPath);
            }
            boldFontSet = createFontSet(minecraft, SMOOTH_BOLD_ID, boldChain, fontSize, oversample);
            if (boldFontSet != null) {
                smoothBoldFont = new Font(id -> boldFontSet, false);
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
                smoothMonoFont = new Font(id -> monoFontSet, false);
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

    private static FontSet createFontSet(
            Minecraft minecraft,
            ResourceLocation id,
            List<Path> fontPaths,
            float size,
            float oversample
    ) {
        List<GlyphProvider> providers = new ArrayList<>();
        // 显式提供基础空白字符宽度，避免空格与制表符缺失
        providers.add(new SpaceProvider(Map.of(
                (int) ' ', Math.max(2.5F, size * 0.30F),
                (int) '\u3000', size * 0.95F,
                (int) '\t', Math.max(10.0F, size * 1.2F)
        )));

        int loaded = 0;
        for (Path path : fontPaths) {
            GlyphProvider provider = loadTrueTypeProvider(path, size, oversample);
            if (provider != null) {
                providers.add(provider);
                loaded++;
            }
        }
        if (loaded == 0) {
            providers.forEach(GlyphProvider::close);
            return null;
        }

        FontSet fontSet = new FontSet(minecraft.getTextureManager(), id);
        fontSet.reload(providers);
        return fontSet;
    }

    private static GlyphProvider loadTrueTypeProvider(Path path, float size, float oversample) {
        ByteBuffer memory = null;
        STBTTFontinfo fontInfo = null;
        try (InputStream stream = Files.newInputStream(path)) {
            memory = TextureUtil.readResource(stream);
            memory.flip();
            fontInfo = STBTTFontinfo.malloc();
            // 显式获取 TTC 字体集的首个字体偏移量，使 msyh.ttc / msyhbd.ttc 在 1.20.1 STB TrueType 下也能正常加载
            int fontOffset = STBTruetype.stbtt_GetFontOffsetForIndex(memory, 0);
            if (fontOffset < 0 || !STBTruetype.stbtt_InitFont(fontInfo, memory, fontOffset)) {
                throw new IllegalStateException("Invalid TrueType font or TTC collection: " + path);
            }
            return new TrueTypeGlyphProvider(memory, fontInfo, size, oversample, 0.0F, 0.0F, "");
        } catch (Throwable throwable) {
            QuestMarkdown.LOGGER.warn("Failed to load TrueType font {}: {}", path, throwable.getMessage());
            if (fontInfo != null) {
                fontInfo.free();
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
