package com.quest_markdown.client.gui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.quest_markdown.client.markdown.FormulaStructureParser;
import com.quest_markdown.client.markdown.FormulaStructureParser.FormulaOccurrence;
import com.quest_markdown.client.markdown.LatexMathRenderer;
import com.quest_markdown.client.markdown.MarkdownFontManager;
import com.quest_markdown.client.markdown.RenderedImageCache;
import dev.ftb.mods.ftblibrary.ui.Panel;
import dev.ftb.mods.ftblibrary.ui.Theme;
import dev.ftb.mods.ftblibrary.ui.Widget;
import dev.ftb.mods.ftblibrary.ui.input.MouseButton;
import dev.ftb.mods.ftblibrary.util.TooltipList;
import dev.ftb.mods.ftbquests.client.gui.MultilineTextEditorScreen;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

// FTB 多行描述编辑器内的“已有公式快捷条”：自动列出当前文本内所有 $...$ / $$...$$ 公式，悬停浮窗渲染实时预览，点击直达公式助手二次编辑
public final class FormulaQuickBarWidget extends Widget {
    private record ChipRect(FormulaOccurrence occ, int x, int y, int w, int h) {
        boolean hit(int mx, int my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final MultilineTextEditorScreen editorScreen;
    private String lastScannedText = "";
    private List<FormulaOccurrence> formulas = List.of();
    private final List<ChipRect> chipRects = new ArrayList<>();
    private int pageOffset = 0;
    private boolean hasPrev;
    private boolean hasNext;
    private int prevX;
    private int nextX;

    public FormulaQuickBarWidget(Panel parent, MultilineTextEditorScreen editorScreen) {
        super(parent);
        this.editorScreen = editorScreen;
    }

    // 返回文本是否从无公式变为有公式（或反之），以便外层决定是否重新排布 textBoxPanel
    public boolean syncText(@Nullable String fullText) {
        String safe = fullText == null ? "" : fullText;
        if (safe.equals(this.lastScannedText)) {
            return false;
        }
        boolean hadAny = !this.formulas.isEmpty();
        this.lastScannedText = safe;
        this.formulas = FormulaStructureParser.findFormulasInText(safe);
        if (this.pageOffset >= this.formulas.size()) {
            this.pageOffset = 0;
        }
        rebuildChipRects();
        return hadAny != !this.formulas.isEmpty();
    }

    public boolean hasFormulas() {
        return !this.formulas.isEmpty();
    }

    public void rebuildChipRects() {
        chipRects.clear();
        hasPrev = false;
        hasNext = false;
        if (width <= 50 || formulas.isEmpty()) {
            return;
        }
        Font font = MarkdownFontManager.bodyFont();
        String prefix = Component.translatable("quest_markdown.formula.quickbar_label").getString();
        int cursorX = font.width(prefix) + 7;
        int limitX = width - 28;

        hasPrev = pageOffset > 0;
        int i = pageOffset;
        while (i < formulas.size()) {
            FormulaOccurrence occ = formulas.get(i);
            String label = occ.shortLabel();
            int cw = Math.min(108, Math.max(42, font.width(label) + 10));
            if (cursorX + cw > limitX && !chipRects.isEmpty()) {
                hasNext = true;
                break;
            }
            chipRects.add(new ChipRect(occ, cursorX, 1, Math.min(cw, Math.max(24, limitX - cursorX)), height - 2));
            cursorX += cw + 3;
            i++;
        }
        if (i < formulas.size()) {
            hasNext = true;
        }
        prevX = width - 25;
        nextX = width - 12;
    }

    @Override
    public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0 || formulas.isEmpty()) {
            return;
        }
        if (chipRects.isEmpty()) {
            rebuildChipRects();
        }
        graphics.fill(x, y, x + w, y + h, 0xEE18202B);
        graphics.fill(x, y, x + w, y + 1, 0xFF334155);
        graphics.fill(x, y + h - 1, x + w, y + h, 0xFF334155);
        graphics.fill(x, y, x + 1, y + h, 0xFF334155);
        graphics.fill(x + w - 1, y, x + w, y + h, 0xFF334155);

        Font font = MarkdownFontManager.bodyFont();
        String prefix = Component.translatable("quest_markdown.formula.quickbar_label").getString();
        graphics.drawString(font, prefix, x + 4, y + Math.max(1, (h - font.lineHeight) / 2), 0xFF93C5FD, false);

        int relMx = getMouseX() - x;
        int relMy = getMouseY() - y;
        ChipRect hoveredChip = null;

        for (ChipRect rect : chipRects) {
            boolean hovered = isMouseOver() && rect.hit(relMx, relMy);
            if (hovered) {
                hoveredChip = rect;
            }
            int bg = hovered
                    ? 0xFF2B6CB0
                    : (rect.occ.blockMode() ? 0xFF24344D : 0xFF222B38);
            int border = hovered
                    ? 0xFF79C0FF
                    : (rect.occ.blockMode() ? 0xFF42638C : 0xFF3A4557);
            int rx = x + rect.x;
            int ry = y + rect.y;
            graphics.fill(rx, ry, rx + rect.w, ry + rect.h, bg);
            graphics.fill(rx, ry, rx + rect.w, ry + 1, border);
            graphics.fill(rx, ry + rect.h - 1, rx + rect.w, ry + rect.h, border);
            graphics.fill(rx, ry, rx + 1, ry + rect.h, border);
            graphics.fill(rx + rect.w - 1, ry, rx + rect.w, ry + rect.h, border);

            String label = font.plainSubstrByWidth(rect.occ.shortLabel(), Math.max(10, rect.w - 6));
            int tw = font.width(label);
            graphics.drawString(
                    font,
                    label,
                    rx + Math.max(2, (rect.w - tw) / 2),
                    ry + Math.max(1, (rect.h - font.lineHeight) / 2),
                    hovered ? 0xFFFFFFFF : 0xFFDCE6F2,
                    false
            );
        }

        if (hasPrev || hasNext) {
            drawArrow(graphics, font, x + prevX, y + 1, 11, h - 2, "‹", hasPrev, isMouseOver() && relMx >= prevX && relMx < prevX + 11);
            drawArrow(graphics, font, x + nextX, y + 1, 11, h - 2, "›", hasNext, isMouseOver() && relMx >= nextX && relMx < nextX + 11);
        }

        // 悬停任意已有公式胶囊时，在快捷条下方弹出高清 LaTeX 实时渲染气泡，无需读源码即可认出对应公式
        if (hoveredChip != null) {
            drawHoverFormulaPreview(graphics, hoveredChip, x, y, w, h);
        }
    }

    private void drawHoverFormulaPreview(GuiGraphics graphics, ChipRect chip, int barX, int barY, int barW, int barH) {
        RenderedImageCache.RenderedTexture tex = chip.occ.blockMode()
                ? LatexMathRenderer.getBlockFormula(chip.occ.latex(), null)
                : LatexMathRenderer.getInlineFormula(chip.occ.latex(), null);

        Font font = MarkdownFontManager.bodyFont();
        String hint = Component.translatable("quest_markdown.formula.quickbar_hint").getString();
        int hintW = font.width(hint);

        int maxCardW = Math.min(280, Math.max(140, barW - 8));
        int maxImgW = maxCardW - 14;
        int maxImgH = 74;

        int drawW = 0;
        int drawH = 0;
        if (tex.isReady()) {
            float scale = Math.min(1.0F, Math.min(maxImgW / tex.logicalWidth(), maxImgH / tex.logicalHeight()));
            drawW = Math.max(1, Math.round(tex.logicalWidth() * scale));
            drawH = Math.max(1, Math.round(tex.logicalHeight() * scale));
        }

        int cardW = Math.min(maxCardW, Math.max(drawW + 14, hintW + 12));
        int cardH = (tex.isReady() ? drawH + 22 : 24);
        int cardX = Math.max(barX + 2, Math.min(barX + chip.x, barX + barW - cardW - 2));
        int cardY = barY + barH + 3;

        graphics.pose().pushPose();
        graphics.pose().translate(0.0F, 0.0F, 350.0F);
        graphics.fill(cardX, cardY, cardX + cardW, cardY + cardH, 0xF5121720);
        graphics.fill(cardX, cardY, cardX + cardW, cardY + 1, 0xFF58A6FF);
        graphics.fill(cardX, cardY + cardH - 1, cardX + cardW, cardY + cardH, 0xFF58A6FF);
        graphics.fill(cardX, cardY, cardX + 1, cardY + cardH, 0xFF58A6FF);
        graphics.fill(cardX + cardW - 1, cardY, cardX + cardW, cardY + cardH, 0xFF58A6FF);

        if (tex.isReady()) {
            int imgX = cardX + (cardW - drawW) / 2;
            int imgY = cardY + 5;
            RenderSystem.enableBlend();
            graphics.blit(tex.textureId(), imgX, imgY, drawW, drawH, 0.0F, 0.0F, tex.pixelWidth(), tex.pixelHeight(), tex.pixelWidth(), tex.pixelHeight());
            graphics.drawString(font, hint, cardX + (cardW - hintW) / 2, cardY + drawH + 9, 0xFF8B9AB0, false);
        } else {
            graphics.drawString(font, hint, cardX + 6, cardY + 7, 0xFF8B9AB0, false);
        }
        graphics.pose().popPose();
    }

    private void drawArrow(GuiGraphics graphics, Font font, int x, int y, int w, int h, String ch, boolean enabled, boolean hovered) {
        int bg = enabled ? (hovered ? 0xFF334155 : 0xFF222B38) : 0xFF151B24;
        graphics.fill(x, y, x + w, y + h, bg);
        int color = enabled ? 0xFFEAF2FA : 0xFF475569;
        graphics.drawString(font, ch, x + Math.max(1, (w - font.width(ch)) / 2), y + Math.max(1, (h - font.lineHeight) / 2), color, false);
    }

    @Override
    public void addMouseOverText(TooltipList list) {
        // 已自带高清公式浮窗预览，避免原版文字 Tooltip 遮挡渲染图
    }

    @Override
    public boolean mousePressed(MouseButton button) {
        if (!button.isLeft() || !isMouseOver() || formulas.isEmpty()) {
            return super.mousePressed(button);
        }
        int relMx = getMouseX() - getX();
        int relMy = getMouseY() - getY();
        if (hasPrev && relMx >= prevX && relMx < prevX + 11) {
            playClickSound();
            pageOffset = Math.max(0, pageOffset - 1);
            rebuildChipRects();
            return true;
        }
        if (hasNext && relMx >= nextX && relMx < nextX + 11) {
            playClickSound();
            pageOffset = Math.min(Math.max(0, formulas.size() - 1), pageOffset + 1);
            rebuildChipRects();
            return true;
        }
        for (ChipRect rect : chipRects) {
            if (rect.hit(relMx, relMy)) {
                playClickSound();
                FormulaEditorLauncher.openForEditorTextBox(editorScreen, rect.occ);
                return true;
            }
        }
        return super.mousePressed(button);
    }
}
