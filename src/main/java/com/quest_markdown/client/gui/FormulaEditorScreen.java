package com.quest_markdown.client.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.markdown.LatexMathRenderer;
import com.quest_markdown.client.markdown.MarkdownFontManager;
import com.quest_markdown.client.markdown.RenderedImageCache;
import dev.ftb.mods.ftblibrary.icon.Icon;
import dev.ftb.mods.ftblibrary.ui.BaseScreen;
import dev.ftb.mods.ftblibrary.ui.MultilineTextBox;
import dev.ftb.mods.ftblibrary.ui.Panel;
import dev.ftb.mods.ftblibrary.ui.SimpleTextButton;
import dev.ftb.mods.ftblibrary.ui.Theme;
import dev.ftb.mods.ftblibrary.ui.Widget;
import dev.ftb.mods.ftblibrary.ui.input.Key;
import dev.ftb.mods.ftblibrary.ui.input.MouseButton;
import dev.ftb.mods.ftblibrary.util.TooltipList;
import dev.ftb.mods.ftbquests.client.gui.FTBQuestsTheme;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Whence;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

// FTB 任务描述编辑器的 LaTeX 公式助手界面：提供两排常用模板按钮、行内/块级模式切换与 JLaTeXMath 实时预览
public final class FormulaEditorScreen extends BaseScreen {
    private static final AtomicInteger PREVIEW_COUNTER = new AtomicInteger(0);
    private static final long PREVIEW_DEBOUNCE_MS = 100L;

    private record TemplateChip(String label, String snippet, String description) {
    }

    // 第一排：基础运算与关系符号
    private static final List<TemplateChip> ROW_BASIC = List.of(
            new TemplateChip("分数", "\\frac{a}{b}", "分数 \\frac{分子}{分母}"),
            new TemplateChip("上标", "^{n}", "上标/次方 ^{指数}"),
            new TemplateChip("下标", "_{i}", "下标 _{序号}"),
            new TemplateChip("根号", "\\sqrt{x}", "平方根 \\sqrt{x}"),
            new TemplateChip("括号", "\\left( \\right)", "自适应大括号 \\left( ... \\right)"),
            new TemplateChip("×", " \\times ", "乘号 \\times"),
            new TemplateChip("·", " \\cdot ", "点乘 \\cdot"),
            new TemplateChip("±", " \\pm ", "正负号 \\pm"),
            new TemplateChip("≠", " \\neq ", "不等于 \\neq"),
            new TemplateChip("≈", " \\approx ", "约等于 \\approx"),
            new TemplateChip("…", "\\dots", "省略号 \\dots")
    );

    // 第二排：高级结构与希腊字母
    private static final List<TemplateChip> ROW_ADVANCED = List.of(
            new TemplateChip("矩阵", "\\begin{bmatrix} 1 & 0 \\\\ 2 & 0 \\end{bmatrix}", "2×2 方括号矩阵"),
            new TemplateChip("方程组", "\\begin{cases} x + y = 0 \\\\ x - y = 2 \\end{cases}", "联立方程组"),
            new TemplateChip("求和", "\\sum_{i=1}^{n} ", "求和 \\sum_{i=1}^{n}"),
            new TemplateChip("积分", "\\int_{a}^{b} f(x)\\,dx", "定积分 \\int_{a}^{b}"),
            new TemplateChip("α", "\\alpha", "希腊字母 α"),
            new TemplateChip("β", "\\beta", "希腊字母 β"),
            new TemplateChip("γ", "\\gamma", "希腊字母 γ"),
            new TemplateChip("δ", "\\delta", "希腊字母 δ"),
            new TemplateChip("π", "\\pi", "圆周率 π"),
            new TemplateChip("∞", "\\infty", "无穷大 ∞"),
            new TemplateChip("间距", "\\quad ", "宽空格 \\quad")
    );

    private final BaseScreen parentScreen;
    private final BiConsumer<String, Boolean> onConfirm;

    private boolean blockMode;
    private final TextBoxWrapper textBoxPanel;
    private final MultilineTextBox textBox;
    private final PreviewWidget previewWidget;
    private final List<TemplateButton> basicButtons = new ArrayList<>();
    private final List<TemplateButton> advancedButtons = new ArrayList<>();
    private ModeToggleButton modeToggleButton;
    private ActionButton clearButton;
    private ActionButton confirmButton;
    private ActionButton cancelButton;

    // 实时预览状态与单个可回收 GPU 纹理
    private String lastText = "";
    private boolean dirtyPreview = true;
    private long lastEditTimeMs = 0L;
    @Nullable
    private ResourceLocation previewTexId;
    private int previewTexW;
    private int previewTexH;
    private float previewLogicalW;
    private float previewLogicalH;
    @Nullable
    private String previewError;

    public FormulaEditorScreen(
            BaseScreen parentScreen,
            String initialFormula,
            boolean initialBlockMode,
            BiConsumer<String, Boolean> onConfirm
    ) {
        this.parentScreen = parentScreen;
        this.blockMode = initialBlockMode;
        this.onConfirm = onConfirm;

        this.textBoxPanel = new TextBoxWrapper(this);
        this.textBox = new MultilineTextBox(this.textBoxPanel);
        this.textBox.setPlaceHolder(Component.translatable("quest_markdown.formula.placeholder"));
        this.textBox.setText(initialFormula == null ? "" : initialFormula);
        this.textBox.seekCursor(Whence.END, 0);
        this.textBox.setFocused(true);
        this.textBox.setValueListener(this::onFormulaChanged);
        this.lastText = this.textBox.getText();

        this.previewWidget = new PreviewWidget(this);

        for (TemplateChip chip : ROW_BASIC) {
            this.basicButtons.add(new TemplateButton(this, chip));
        }
        for (TemplateChip chip : ROW_ADVANCED) {
            this.advancedButtons.add(new TemplateButton(this, chip));
        }
    }

    @Override
    public boolean onInit() {
        int maxW = Math.max(300, getScreen().getGuiScaledWidth() - 16);
        int maxH = Math.max(200, getScreen().getGuiScaledHeight() - 12);
        setWidth(Math.min(404, maxW));
        setHeight(Math.min(226, maxH));
        // 打开界面时立即渲染一次初始公式预览
        rebuildPreviewNow();
        return true;
    }

    @Override
    public Theme getTheme() {
        return FTBQuestsTheme.INSTANCE;
    }

    @Override
    public void addWidgets() {
        this.modeToggleButton = new ModeToggleButton(this);
        add(this.modeToggleButton);
        for (TemplateButton btn : basicButtons) {
            add(btn);
        }
        for (TemplateButton btn : advancedButtons) {
            add(btn);
        }
        add(this.textBoxPanel);
        add(this.previewWidget);

        this.clearButton = new ActionButton(
                this,
                Component.translatable("quest_markdown.formula.clear"),
                0xFF3A414E,
                0xFF4C5668,
                this::clearFormula
        );
        this.confirmButton = new ActionButton(
                this,
                Component.translatable("quest_markdown.formula.insert"),
                0xFF246A46,
                0xFF2E8557,
                this::confirmAndClose
        );
        this.cancelButton = new ActionButton(
                this,
                Component.translatable("quest_markdown.formula.cancel"),
                0xFF6A2A2E,
                0xFF84353A,
                this::cancelAndClose
        );
        add(this.clearButton);
        add(this.confirmButton);
        add(this.cancelButton);
    }

    @Override
    public void alignWidgets() {
        int pad = 8;
        int innerW = width - pad * 2;

        // 顶栏右侧模式切换按钮
        int toggleW = 104;
        this.modeToggleButton.setPosAndSize(width - pad - toggleW, 5, toggleW, 15);

        // 两排模板按钮均匀铺满宽度
        layoutChipRow(basicButtons, pad, 25, innerW, 15, 2);
        layoutChipRow(advancedButtons, pad, 43, innerW, 15, 2);

        // 中部公式输入区与下部实时预览区按可用高度动态分配
        int bottomBarH = 18;
        int bottomY = height - pad - bottomBarH;
        int middleTop = 62;
        int availableMiddle = Math.max(88, bottomY - middleTop - 6);
        int inputH = Math.max(36, Math.min(54, availableMiddle * 42 / 100));
        int previewY = middleTop + inputH + 5;
        int previewH = Math.max(44, bottomY - previewY - 5);

        this.textBoxPanel.setPosAndSize(pad, middleTop, innerW, inputH);
        this.textBoxPanel.alignWidgets();
        this.previewWidget.setPosAndSize(pad, previewY, innerW, previewH);

        // 底部按钮行
        this.clearButton.setPosAndSize(pad, bottomY, 46, bottomBarH);
        int cancelW = 68;
        int confirmW = 114;
        this.cancelButton.setPosAndSize(width - pad - cancelW, bottomY, cancelW, bottomBarH);
        this.confirmButton.setPosAndSize(width - pad - cancelW - 6 - confirmW, bottomY, confirmW, bottomBarH);
    }

    private void layoutChipRow(List<TemplateButton> buttons, int startX, int y, int totalWidth, int btnH, int gap) {
        int count = buttons.size();
        if (count == 0) {
            return;
        }
        int totalGap = gap * (count - 1);
        int baseW = Math.max(16, (totalWidth - totalGap) / count);
        int remainder = Math.max(0, totalWidth - totalGap - baseW * count);
        int x = startX;
        for (int i = 0; i < count; i++) {
            int w = baseW + (i < remainder ? 1 : 0);
            buttons.get(i).setPosAndSize(x, y, w, btnH);
            x += w + gap;
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (dirtyPreview && System.currentTimeMillis() - lastEditTimeMs >= PREVIEW_DEBOUNCE_MS) {
            rebuildPreviewNow();
        }
    }

    @Override
    public void drawBackground(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
        // 深色简洁卡片底板与边框
        graphics.fill(x, y, x + w, y + h, 0xF21B2028);
        graphics.fill(x, y, x + w, y + 1, 0xFF475569);
        graphics.fill(x, y + h - 1, x + w, y + h, 0xFF475569);
        graphics.fill(x, y, x + 1, y + h, 0xFF475569);
        graphics.fill(x + w - 1, y, x + w, y + h, 0xFF475569);

        // 顶栏底色与标题
        graphics.fill(x + 1, y + 1, x + w - 1, y + 22, 0xFF232A36);
        graphics.fill(x + 1, y + 22, x + w - 1, y + 23, 0xFF364152);
        Font font = MarkdownFontManager.boldFont();
        graphics.drawString(font, Component.translatable("quest_markdown.formula.title"), x + 8, y + 7, 0xFFEAF2FA, false);
    }

    @Override
    public boolean keyPressed(Key key) {
        if (key.esc()) {
            cancelAndClose();
            return true;
        }
        if (key.enter() && (Screen.hasControlDown() || Screen.hasShiftDown())) {
            confirmAndClose();
            return true;
        }
        if (super.keyPressed(key)) {
            return true;
        }
        if (this.textBox.isFocused()) {
            this.textBox.keyPressed(key);
            return true;
        }
        return false;
    }

    @Override
    public void onClosed() {
        releasePreviewTexture();
        super.onClosed();
    }

    private void onFormulaChanged(String newValue) {
        this.lastText = newValue == null ? "" : newValue;
        this.dirtyPreview = true;
        this.lastEditTimeMs = System.currentTimeMillis();
    }

    private void insertSnippet(String snippet) {
        this.textBox.setFocused(true);
        this.textBox.insertText(snippet);
        this.lastText = this.textBox.getText();
        rebuildPreviewNow();
    }

    private void toggleMode() {
        this.blockMode = !this.blockMode;
        rebuildPreviewNow();
    }

    private void clearFormula() {
        this.textBox.setText("");
        this.textBox.setFocused(true);
        this.lastText = "";
        rebuildPreviewNow();
    }

    private void confirmAndClose() {
        String formula = this.textBox.getText().trim();
        boolean isBlock = this.blockMode;
        releasePreviewTexture();
        this.parentScreen.openGui();
        if (!formula.isEmpty()) {
            this.onConfirm.accept(formula, isBlock);
        }
    }

    private void cancelAndClose() {
        releasePreviewTexture();
        this.parentScreen.openGui();
    }

    private void rebuildPreviewNow() {
        this.dirtyPreview = false;
        releasePreviewTexture();
        this.previewError = null;

        String trimmed = this.lastText == null ? "" : this.lastText.trim();
        if (trimmed.isEmpty()) {
            return;
        }

        // 若用户在块级输入框内按了回车换行，自动合并为单行或保留合法 LaTeX 换行
        String singleLine = trimmed.replace("\r\n", "\n").replace("\n", " ");
        RenderedImageCache.RenderOutput out = LatexMathRenderer.renderPreviewOutput(singleLine, this.blockMode);
        if (out.errorMessage() != null || out.image() == null) {
            this.previewError = out.errorMessage() != null ? out.errorMessage() : "Invalid LaTeX";
            return;
        }

        BufferedImage img = out.image();
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getTextureManager() == null) {
            this.previewError = "TextureManager unavailable";
            return;
        }

        NativeImage nativeImage = RenderedImageCache.toNativeImage(img);
        DynamicTexture dyn = new DynamicTexture(nativeImage);
        dyn.setFilter(true, false);
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(
                QuestMarkdown.MOD_ID,
                "formula_preview/" + PREVIEW_COUNTER.incrementAndGet()
        );
        mc.getTextureManager().register(id, dyn);

        this.previewTexId = id;
        this.previewTexW = img.getWidth();
        this.previewTexH = img.getHeight();
        float scale = Math.max(1.0F, out.scale());
        this.previewLogicalW = this.previewTexW / scale;
        this.previewLogicalH = this.previewTexH / scale;
    }

    private void releasePreviewTexture() {
        if (this.previewTexId != null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getTextureManager() != null) {
                mc.getTextureManager().release(this.previewTexId);
            }
            this.previewTexId = null;
            this.previewTexW = 0;
            this.previewTexH = 0;
            this.previewLogicalW = 0.0F;
            this.previewLogicalH = 0.0F;
        }
    }

    private final class TextBoxWrapper extends Panel {
        private TextBoxWrapper(Panel parent) {
            super(parent);
        }

        @Override
        public void addWidgets() {
            add(textBox);
        }

        @Override
        public void alignWidgets() {
            textBox.setPos(3, 3);
            textBox.setWidth(Math.max(40, width - 6));
            textBox.setHeight(Math.max(24, height - 6));
        }

        @Override
        public void drawBackground(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            graphics.fill(x, y, x + w, y + h, 0xFF10151C);
            int border = textBox.isFocused() ? 0xFF58A6FF : 0xFF3A4454;
            graphics.fill(x, y, x + w, y + 1, border);
            graphics.fill(x, y + h - 1, x + w, y + h, border);
            graphics.fill(x, y, x + 1, y + h, border);
            graphics.fill(x + w - 1, y, x + w, y + h, border);
        }

        @Override
        public boolean mousePressed(MouseButton button) {
            boolean res = super.mousePressed(button);
            textBox.setFocused(isMouseOver());
            return res;
        }
    }

    private final class PreviewWidget extends Widget {
        private PreviewWidget(Panel parent) {
            super(parent);
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            graphics.fill(x, y, x + w, y + h, 0xFF141A22);
            graphics.fill(x, y, x + w, y + 1, 0xFF334155);
            graphics.fill(x, y + h - 1, x + w, y + h, 0xFF334155);
            graphics.fill(x, y, x + 1, y + h, 0xFF334155);
            graphics.fill(x + w - 1, y, x + w, y + h, 0xFF334155);

            Font labelFont = MarkdownFontManager.bodyFont();
            Component header = Component.translatable("quest_markdown.formula.preview_label");
            graphics.drawString(labelFont, header, x + 6, y + 4, 0xFF8B9AB0, false);

            int contentTop = y + 16;
            int contentH = Math.max(12, h - 20);
            int contentW = Math.max(20, w - 12);

            if (previewTexId != null && previewTexW > 0 && previewTexH > 0) {
                float scale = Math.min(1.0F, Math.min(contentW / previewLogicalW, contentH / previewLogicalH));
                int drawW = Math.max(1, Math.round(previewLogicalW * scale));
                int drawH = Math.max(1, Math.round(previewLogicalH * scale));
                int drawX = x + (w - drawW) / 2;
                int drawY = contentTop + Math.max(0, (contentH - drawH) / 2);
                RenderSystem.enableBlend();
                graphics.blit(
                        previewTexId,
                        drawX,
                        drawY,
                        drawW,
                        drawH,
                        0.0F,
                        0.0F,
                        previewTexW,
                        previewTexH,
                        previewTexW,
                        previewTexH
                );
            } else if (previewError != null) {
                String msg = Component.translatable("quest_markdown.formula.preview_error", previewError).getString();
                String trimmedMsg = labelFont.plainSubstrByWidth(msg, contentW);
                graphics.drawString(labelFont, trimmedMsg, x + 6, contentTop + Math.max(0, (contentH - 10) / 2), 0xFFFF7B72, false);
            } else {
                Component emptyHint = Component.translatable("quest_markdown.formula.preview_empty");
                int hintW = labelFont.width(emptyHint);
                int drawX = x + Math.max(6, (w - hintW) / 2);
                int drawY = contentTop + Math.max(0, (contentH - 10) / 2);
                graphics.drawString(labelFont, emptyHint, drawX, drawY, 0xFF64748B, false);
            }
        }
    }

    private final class TemplateButton extends SimpleTextButton {
        private final TemplateChip chip;

        private TemplateButton(Panel parent, TemplateChip chip) {
            super(parent, Component.literal(chip.label()), Icon.empty());
            this.chip = chip;
        }

        @Override
        public void onClicked(MouseButton button) {
            if (button.isLeft()) {
                playClickSound();
                insertSnippet(chip.snippet());
            }
        }

        @Override
        public void addMouseOverText(TooltipList list) {
            list.string(chip.description());
            list.add(Component.literal(chip.snippet()).withStyle(ChatFormatting.GRAY));
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            int bg = isMouseOver() ? 0xFF334155 : 0xFF252D3B;
            int border = isMouseOver() ? 0xFF58A6FF : 0xFF3A4454;
            graphics.fill(x, y, x + w, y + h, bg);
            graphics.fill(x, y, x + w, y + 1, border);
            graphics.fill(x, y + h - 1, x + w, y + h, border);
            graphics.fill(x, y, x + 1, y + h, border);
            graphics.fill(x + w - 1, y, x + w, y + h, border);

            Font font = MarkdownFontManager.bodyFont();
            String text = chip.label();
            int tw = font.width(text);
            int tx = x + Math.max(1, (w - tw) / 2);
            int ty = y + Math.max(1, (h - font.lineHeight) / 2);
            graphics.drawString(font, text, tx, ty, isMouseOver() ? 0xFFFFFFFF : 0xFFDCE6F2, false);
        }
    }

    private final class ModeToggleButton extends SimpleTextButton {
        private ModeToggleButton(Panel parent) {
            super(parent, Component.empty(), Icon.empty());
        }

        @Override
        public void onClicked(MouseButton button) {
            if (button.isLeft()) {
                playClickSound();
                toggleMode();
            }
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            int bg = blockMode
                    ? (isMouseOver() ? 0xFF2B6CB0 : 0xFF1E4E8C)
                    : (isMouseOver() ? 0xFF334155 : 0xFF283242);
            int border = blockMode ? 0xFF63B3ED : 0xFF475569;
            graphics.fill(x, y, x + w, y + h, bg);
            graphics.fill(x, y, x + w, y + 1, border);
            graphics.fill(x, y + h - 1, x + w, y + h, border);
            graphics.fill(x, y, x + 1, y + h, border);
            graphics.fill(x + w - 1, y, x + w, y + h, border);

            Component text = Component.translatable(
                    blockMode ? "quest_markdown.formula.mode_block" : "quest_markdown.formula.mode_inline"
            );
            Font font = MarkdownFontManager.bodyFont();
            int tw = font.width(text);
            int tx = x + Math.max(2, (w - tw) / 2);
            int ty = y + Math.max(1, (h - font.lineHeight) / 2);
            graphics.drawString(font, text, tx, ty, 0xFFFFFFFF, false);
        }
    }

    private static final class ActionButton extends SimpleTextButton {
        private final Component label;
        private final int normalBg;
        private final int hoverBg;
        private final Runnable action;

        private ActionButton(Panel parent, Component label, int normalBg, int hoverBg, Runnable action) {
            super(parent, label, Icon.empty());
            this.label = label;
            this.normalBg = normalBg;
            this.hoverBg = hoverBg;
            this.action = action;
        }

        @Override
        public void onClicked(MouseButton button) {
            if (button.isLeft()) {
                playClickSound();
                action.run();
            }
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            int bg = isMouseOver() ? hoverBg : normalBg;
            graphics.fill(x, y, x + w, y + h, bg);
            int border = isMouseOver() ? 0xAAFFFFFF : 0x44FFFFFF;
            graphics.fill(x, y, x + w, y + 1, border);
            graphics.fill(x, y + h - 1, x + w, y + h, border);
            graphics.fill(x, y, x + 1, y + h, border);
            graphics.fill(x + w - 1, y, x + w, y + h, border);

            Font font = MarkdownFontManager.bodyFont();
            int tw = font.width(label);
            int tx = x + Math.max(2, (w - tw) / 2);
            int ty = y + Math.max(1, (h - font.lineHeight) / 2);
            graphics.drawString(font, label, tx, ty, 0xFFFFFFFF, false);
        }
    }
}
