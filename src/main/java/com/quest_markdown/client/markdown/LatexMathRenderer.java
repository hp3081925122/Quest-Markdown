package com.quest_markdown.client.markdown;

import org.jetbrains.annotations.Nullable;
import org.scilab.forge.jlatexmath.TeXConstants;
import org.scilab.forge.jlatexmath.TeXFormula;
import org.scilab.forge.jlatexmath.TeXIcon;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

// 基于 JLaTeXMath 的离屏 LaTeX 数学公式渲染器，支持块级/行内公式与自动继承文字颜色
public final class LatexMathRenderer {
    private static final float SUPERSAMPLE = 2.0F;
    private static final int DEFAULT_FORMULA_RGB = 0xEDF2F7;

    private LatexMathRenderer() {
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
                () -> render(trimmed, 16.0F * SUPERSAMPLE, TeXConstants.STYLE_DISPLAY, 6, new Color(rgb))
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
                () -> render(trimmed, 11.5F * SUPERSAMPLE, TeXConstants.STYLE_TEXT, 2, new Color(rgb))
        );
    }

    // 供公式助手实时预览使用，直接返回渲染输出而不写入全局纹理缓存
    public static RenderedImageCache.RenderOutput renderPreviewOutput(String latex, boolean blockMode) {
        String trimmed = latex == null ? "" : latex.trim();
        float pointSize = (blockMode ? 16.0F : 12.5F) * SUPERSAMPLE;
        int style = blockMode ? TeXConstants.STYLE_DISPLAY : TeXConstants.STYLE_TEXT;
        int inset = blockMode ? 6 : 4;
        return render(trimmed, pointSize, style, inset, new Color(DEFAULT_FORMULA_RGB));
    }

    private static RenderedImageCache.RenderOutput render(String latex, float pointSize, int style, int inset, Color color) {
        if (latex.isEmpty()) {
            return RenderedImageCache.RenderOutput.error("Empty LaTeX formula");
        }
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
            return RenderedImageCache.RenderOutput.ok(image, SUPERSAMPLE);
        } catch (Throwable throwable) {
            return RenderedImageCache.RenderOutput.error(throwable.getMessage());
        }
    }
}
