package com.quest_markdown.client.markdown;

import com.quest_markdown.QuestMarkdown;
import org.jetbrains.annotations.Nullable;
import org.scilab.forge.jlatexmath.TeXConstants;
import org.scilab.forge.jlatexmath.TeXFormula;
import org.scilab.forge.jlatexmath.TeXIcon;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Locale;

// 基于 JLaTeXMath 的离屏 LaTeX 数学公式渲染器，支持块级/行内公式、自动继承文字颜色、后台预热与深底亮字清晰度增强
public final class LatexMathRenderer {
    private static final float SUPERSAMPLE = 3.0F;
    private static final int DEFAULT_FORMULA_RGB = 0xFFFFFF;
    // 行内公式笔画极细，在 sRGB 深色背景上需要更强的覆盖率 Gamma 补偿，避免与旁边正常文字对比显得发灰发透明
    private static final double INLINE_ALPHA_GAMMA = 0.52D;
    private static final double DISPLAY_ALPHA_GAMMA = 0.62D;
    // 保护 JLaTeXMath 内部共享缓存，防止后台预热/预渲染与主线程并发调用时出现竞态
    private static final Object LATEX_LOCK = new Object();
    private static volatile boolean warmedUp = false;

    private LatexMathRenderer() {
    }

    // 在后台线程预热 JLaTeXMath 类初始化、XML 配置解析、内置数学 TTF 字体与 Java2D 管线，消除首次打开含公式任务时的主线程卡顿
    public static void warmup() {
        if (warmedUp) {
            return;
        }
        long startNs = System.nanoTime();
        synchronized (LATEX_LOCK) {
            if (warmedUp) {
                return;
            }
            try {
                TeXFormula probe = new TeXFormula("x=\\frac{1}{2}");
                TeXIcon icon = probe.createTeXIcon(TeXConstants.STYLE_TEXT, 18.0F);
                icon.setInsets(new Insets(1, 1, 1, 1));
                icon.setForeground(Color.WHITE);
                BufferedImage img = new BufferedImage(
                        Math.max(1, icon.getIconWidth()),
                        Math.max(1, icon.getIconHeight()),
                        BufferedImage.TYPE_INT_ARGB
                );
                Graphics2D g2 = img.createGraphics();
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    icon.paintIcon(null, g2, 0, 0);
                } finally {
                    g2.dispose();
                }
                warmedUp = true;
                double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0D;
                QuestMarkdown.LOGGER.info(
                        "Warmed up JLaTeXMath renderer in {} ms",
                        String.format(Locale.ROOT, "%.2f", elapsedMs)
                );
            } catch (Throwable throwable) {
                QuestMarkdown.LOGGER.warn("Failed to warm up JLaTeXMath renderer: {}", throwable.getMessage());
            }
        }
    }

    // 后台线程预渲染块级公式并写入待上传池
    public static void preRenderBlock(String latex, @Nullable Integer rgbColor) {
        String trimmed = latex == null ? "" : latex.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        int rgb = rgbColor != null ? (rgbColor & 0xFFFFFF) : DEFAULT_FORMULA_RGB;
        String key = Integer.toHexString(rgb) + "|" + trimmed;
        if (RenderedImageCache.hasCachedOrPreRendered("math_block", key)) {
            return;
        }
        RenderedImageCache.RenderOutput out = render(trimmed, 16.0F * SUPERSAMPLE, TeXConstants.STYLE_DISPLAY, 8, new Color(rgb), DISPLAY_ALPHA_GAMMA);
        RenderedImageCache.putPreRendered("math_block", key, out);
    }

    // 后台线程预渲染行内公式并写入待上传池
    public static void preRenderInline(String latex, @Nullable Integer rgbColor) {
        String trimmed = latex == null ? "" : latex.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        int rgb = rgbColor != null ? (rgbColor & 0xFFFFFF) : DEFAULT_FORMULA_RGB;
        String key = Integer.toHexString(rgb) + "|" + trimmed;
        if (RenderedImageCache.hasCachedOrPreRendered("math_inline", key)) {
            return;
        }
        RenderedImageCache.RenderOutput out = render(trimmed, 12.5F * SUPERSAMPLE, TeXConstants.STYLE_TEXT, 3, new Color(rgb), INLINE_ALPHA_GAMMA);
        RenderedImageCache.putPreRendered("math_inline", key, out);
    }

    public static RenderedImageCache.RenderedTexture getBlockFormula(String latex) {
        return getBlockFormula(latex, null);
    }

    public static RenderedImageCache.RenderedTexture getBlockFormula(String latex, @Nullable Integer rgbColor) {
        String trimmed = latex == null ? "" : latex.trim();
        int rgb = rgbColor != null ? (rgbColor & 0xFFFFFF) : DEFAULT_FORMULA_RGB;
        String key = Integer.toHexString(rgb) + "|" + trimmed;
        return RenderedImageCache.getOrCreate(
                "math_block",
                key,
                () -> render(trimmed, 16.0F * SUPERSAMPLE, TeXConstants.STYLE_DISPLAY, 8, new Color(rgb), DISPLAY_ALPHA_GAMMA)
        );
    }

    public static RenderedImageCache.RenderedTexture getInlineFormula(String latex) {
        return getInlineFormula(latex, null);
    }

    public static RenderedImageCache.RenderedTexture getInlineFormula(String latex, @Nullable Integer rgbColor) {
        String trimmed = latex == null ? "" : latex.trim();
        int rgb = rgbColor != null ? (rgbColor & 0xFFFFFF) : DEFAULT_FORMULA_RGB;
        String key = Integer.toHexString(rgb) + "|" + trimmed;
        return RenderedImageCache.getOrCreate(
                "math_inline",
                key,
                () -> render(trimmed, 12.5F * SUPERSAMPLE, TeXConstants.STYLE_TEXT, 3, new Color(rgb), INLINE_ALPHA_GAMMA)
        );
    }

    // 供公式助手实时预览使用，直接返回渲染输出而不写入全局纹理缓存
    public static RenderedImageCache.RenderOutput renderPreviewOutput(String latex, boolean blockMode) {
        String trimmed = latex == null ? "" : latex.trim();
        float pointSize = (blockMode ? 16.0F : 13.0F) * SUPERSAMPLE;
        int style = blockMode ? TeXConstants.STYLE_DISPLAY : TeXConstants.STYLE_TEXT;
        int inset = blockMode ? 8 : 5;
        double gamma = blockMode ? DISPLAY_ALPHA_GAMMA : INLINE_ALPHA_GAMMA;
        return render(trimmed, pointSize, style, inset, new Color(DEFAULT_FORMULA_RGB), gamma);
    }

    private static RenderedImageCache.RenderOutput render(
            String latex,
            float pointSize,
            int style,
            int inset,
            Color color,
            double alphaGamma
    ) {
        if (latex.isEmpty()) {
            return RenderedImageCache.RenderOutput.error("Empty LaTeX formula");
        }
        synchronized (LATEX_LOCK) {
            try {
                TeXFormula formula = new TeXFormula(latex);
                TeXIcon icon = formula.createTeXIcon(style, pointSize);
                icon.setInsets(new Insets(inset, inset, inset, inset));
                icon.setForeground(color);

                int width = Math.max(1, icon.getIconWidth());
                int height = Math.max(1, icon.getIconHeight());
                if (width > 4096 || height > 4096) {
                    return RenderedImageCache.RenderOutput.error("Formula image too large");
                }

                BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g2 = image.createGraphics();
                try {
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                    g2.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
                    icon.paintIcon(null, g2, 0, 0);
                } finally {
                    g2.dispose();
                }

                warmedUp = true;
                boolean multiColor = postProcessFormulaImage(image, color.getRGB() & 0xFFFFFF, alphaGamma);
                QuestMarkdown.LOGGER.debug(
                        "Rendered LaTeX formula (style={}, pt={}, ss={}, rgb=#{}, size={}x{}, gamma={}, multiColor={})",
                        style == TeXConstants.STYLE_DISPLAY ? "display" : "text",
                        pointSize,
                        SUPERSAMPLE,
                        String.format("%06X", color.getRGB() & 0xFFFFFF),
                        width,
                        height,
                        alphaGamma,
                        multiColor
                );
                return RenderedImageCache.RenderOutput.ok(image, SUPERSAMPLE);
            } catch (Throwable throwable) {
                return RenderedImageCache.RenderOutput.error(throwable.getMessage());
            }
        }
    }

    // 消除透明黑底 (0,0,0,0) 在 OpenGL GL_LINEAR 双线性缩放时的暗边渗色，并对深底亮字细笔画做 sRGB Alpha Gamma 提亮
    private static boolean postProcessFormulaImage(BufferedImage image, int baseRgb, double alphaGamma) {
        int width = image.getWidth();
        int height = image.getHeight();
        int total = width * height;
        int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);

        int[] alphaLut = new int[256];
        alphaLut[0] = 0;
        for (int a = 1; a < 256; a++) {
            double boosted = Math.pow(a / 255.0D, alphaGamma);
            alphaLut[a] = Math.min(255, Math.max(1, (int) Math.round(boosted * 255.0D)));
        }

        int baseR = (baseRgb >>> 16) & 0xFF;
        int baseG = (baseRgb >>> 8) & 0xFF;
        int baseB = baseRgb & 0xFF;

        // 检测公式内部是否使用了 \color{...} 等多色命令
        boolean multiColor = false;
        for (int i = 0; i < total; i++) {
            int argb = pixels[i];
            int a = (argb >>> 24) & 0xFF;
            if (a >= 64) {
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                if (Math.abs(r - baseR) > 24 || Math.abs(g - baseG) > 24 || Math.abs(b - baseB) > 24) {
                    multiColor = true;
                    break;
                }
            }
        }

        if (!multiColor) {
            // 单色公式：所有像素（含透明背景）统一使用前景色 RGB，彻底避免双线性插值混入黑色，同时提亮抗锯齿覆盖率
            for (int i = 0; i < total; i++) {
                int a = (pixels[i] >>> 24) & 0xFF;
                pixels[i] = (alphaLut[a] << 24) | baseRgb;
            }
            image.setRGB(0, 0, width, height, pixels, 0, width);
            return false;
        }

        // 多色公式：保留每个前景像素自身颜色，将邻域前景 RGB 向相邻透明像素扩散 2 轮以防黑边，并提亮 Alpha
        int[] bleedRgb = new int[total];
        boolean[] hasColor = new boolean[total];
        for (int i = 0; i < total; i++) {
            int argb = pixels[i];
            int a = (argb >>> 24) & 0xFF;
            if (a > 0) {
                bleedRgb[i] = argb & 0xFFFFFF;
                hasColor[i] = true;
            } else {
                bleedRgb[i] = baseRgb;
            }
        }
        for (int pass = 0; pass < 2; pass++) {
            int[] nextRgb = bleedRgb.clone();
            boolean[] nextHas = hasColor.clone();
            for (int y = 0; y < height; y++) {
                int row = y * width;
                for (int x = 0; x < width; x++) {
                    int idx = row + x;
                    if (hasColor[idx]) {
                        continue;
                    }
                    int bestAlpha = -1;
                    int bestRgb = baseRgb;
                    for (int dy = -1; dy <= 1; dy++) {
                        int ny = y + dy;
                        if (ny < 0 || ny >= height) {
                            continue;
                        }
                        int nrow = ny * width;
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = x + dx;
                            if (nx < 0 || nx >= width || (dx == 0 && dy == 0)) {
                                continue;
                            }
                            int nidx = nrow + nx;
                            if (hasColor[nidx]) {
                                int na = (pixels[nidx] >>> 24) & 0xFF;
                                if (na > bestAlpha) {
                                    bestAlpha = na;
                                    bestRgb = bleedRgb[nidx];
                                }
                            }
                        }
                    }
                    if (bestAlpha >= 0) {
                        nextRgb[idx] = bestRgb;
                        nextHas[idx] = true;
                    }
                }
            }
            bleedRgb = nextRgb;
            hasColor = nextHas;
        }

        for (int i = 0; i < total; i++) {
            int a = (pixels[i] >>> 24) & 0xFF;
            pixels[i] = (alphaLut[a] << 24) | bleedRgb[i];
        }
        image.setRGB(0, 0, width, height, pixels, 0, width);
        return true;
    }
}
