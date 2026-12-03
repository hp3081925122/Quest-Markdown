package com.quest_markdown.client.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.markdown.FormulaStructureParser;
import com.quest_markdown.client.markdown.FormulaStructureParser.StructureKind;
import com.quest_markdown.client.markdown.FormulaStructureParser.StructureSpan;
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

// FTB 任务描述编辑器的 LaTeX 公式助手界面：
// 支持带参模板弹窗填数、结构快改胶囊精准二次修改、纯符号一键防粘连插入、行内/块级切换与 JLaTeXMath 实时预览
public final class FormulaEditorScreen extends BaseScreen {
    private static final AtomicInteger PREVIEW_COUNTER = new AtomicInteger(0);
    private static final long PREVIEW_DEBOUNCE_MS = 100L;

    private record TemplateChip(
            String label,
            @Nullable StructureKind paramKind,
            String directSnippet,
            String description
    ) {
        static TemplateChip param(String label, StructureKind kind, String description) {
            return new TemplateChip(label, kind, "", description);
        }

        static TemplateChip symbol(String label, String snippet, String description) {
            return new TemplateChip(label, null, snippet, description);
        }
    }

    // 第一排：带参基础模板与常用运算符（带参项点击弹出填参表单，纯符号单击直出并自动留空防粘连）
    private static final List<TemplateChip> ROW_BASIC = List.of(
            TemplateChip.param("分数", StructureKind.FRAC, "弹出填参框：填写分子与分母"),
            TemplateChip.param("上标", StructureKind.POW, "弹出填参框：填写上标 / 指数"),
            TemplateChip.param("下标", StructureKind.SUB, "弹出填参框：填写下标"),
            TemplateChip.param("根号", StructureKind.SQRT, "弹出填参框：填写根号内表达式与可选根次"),
            TemplateChip.symbol("括号", "\\left(  \\right) ", "自适应大括号 \\left( ... \\right)"),
            TemplateChip.symbol("×", " \\times ", "乘号 \\times"),
            TemplateChip.symbol("·", " \\cdot ", "点乘 \\cdot"),
            TemplateChip.symbol("±", " \\pm ", "正负号 \\pm"),
            TemplateChip.symbol("≠", " \\neq ", "不等于 \\neq"),
            TemplateChip.symbol("≈", " \\approx ", "约等于 \\approx"),
            TemplateChip.symbol("…", "\\dots ", "省略号 \\dots")
    );

    // 第二排：高级带参结构与常用希腊字母
    private static final List<TemplateChip> ROW_ADVANCED = List.of(
            TemplateChip.param("矩阵", StructureKind.MATRIX, "弹出矩阵网格：自选行列与括号类型填数字"),
            TemplateChip.param("方程组", StructureKind.CASES, "弹出方程组表单：逐行填写条件/方程"),
            TemplateChip.param("求和", StructureKind.SUM, "弹出填参框：填写下限、上限与通项"),
            TemplateChip.param("积分", StructureKind.INT, "弹出填参框：填写下限、上限与被积式"),
            TemplateChip.symbol("α", "\\alpha ", "希腊字母 α"),
            TemplateChip.symbol("β", "\\beta ", "希腊字母 β"),
            TemplateChip.symbol("γ", "\\gamma ", "希腊字母 γ"),
            TemplateChip.symbol("δ", "\\delta ", "希腊字母 δ"),
            TemplateChip.symbol("π", "\\pi ", "圆周率 π"),
            TemplateChip.symbol("∞", "\\infty ", "无穷大 ∞"),
            TemplateChip.symbol("间距", "\\quad ", "宽空格 \\quad")
    );

    private final BaseScreen parentScreen;
    private final BiConsumer<String, Boolean> onConfirm;

    private boolean blockMode;
    private final TextBoxWrapper textBoxPanel;
    private final MultilineTextBox textBox;
    private final StructureChipBar structureChipBar;
    private final PreviewWidget previewWidget;
    private final List<TemplateButton> basicButtons = new ArrayList<>();
    private final List<TemplateButton> advancedButtons = new ArrayList<>();
    private ModeToggleButton modeToggleButton;
    private ActionButton clearButton;
    private ActionButton confirmButton;
    private ActionButton cancelButton;

    // 当前公式中扫描到的可可视化二次编辑结构块
    private List<StructureSpan> detectedStructures = List.of();
    private int structurePageOffset = 0;

    // 实时预览状态与单个可回收 GPU 纹理
    private String lastText = "";
    private boolean initialTextApplied = false;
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
        this.lastText = initialFormula == null ? "" : initialFormula;
        this.textBox.setFocused(true);
        this.textBox.setValueListener(this::onFormulaChanged);

        this.structureChipBar = new StructureChipBar(this);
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
        int maxH = Math.max(200, getScreen().getGuiScaledHeight() - 10);
        setWidth(Math.min(410, maxW));
        setHeight(Math.min(230, maxH));
        rebuildStructures();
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
        add(this.structureChipBar);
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

        int toggleW = 104;
        this.modeToggleButton.setPosAndSize(width - pad - toggleW, 5, toggleW, 15);

        layoutChipRow(basicButtons, pad, 25, innerW, 15, 2);
        layoutChipRow(advancedButtons, pad, 43, innerW, 15, 2);

        int bottomBarH = 18;
        int bottomY = height - pad - bottomBarH;
        int middleTop = 62;
        int structBarH = 17;
        int availableForInputAndPreview = Math.max(76, bottomY - middleTop - structBarH - 12);
        int inputH = Math.max(30, Math.min(44, availableForInputAndPreview * 38 / 100));
        int structY = middleTop + inputH + 4;
        int previewY = structY + structBarH + 4;
        int previewH = Math.max(40, bottomY - previewY - 4);

        this.textBoxPanel.setPosAndSize(pad, middleTop, innerW, inputH);
        this.textBoxPanel.alignWidgets();
        this.structureChipBar.setPosAndSize(pad, structY, innerW, structBarH);
        this.previewWidget.setPosAndSize(pad, previewY, innerW, previewH);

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
            rebuildStructures();
            rebuildPreviewNow();
        }
    }

    @Override
    public void drawBackground(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
        graphics.fill(x, y, x + w, y + h, 0xF21B2028);
        graphics.fill(x, y, x + w, y + 1, 0xFF475569);
        graphics.fill(x, y + h - 1, x + w, y + h, 0xFF475569);
        graphics.fill(x, y, x + 1, y + h, 0xFF475569);
        graphics.fill(x + w - 1, y, x + w, y + h, 0xFF475569);

        graphics.fill(x + 1, y + 1, x + w - 1, y + 22, 0xFF232A36);
        graphics.fill(x + 1, y + 22, x + w - 1, y + 23, 0xFF364152);
        Font font = MarkdownFontManager.boldFont();
        Component title = MarkdownFontManager.isModernUiTextEngineActive()
                ? Component.translatable("quest_markdown.formula.title").withStyle(ChatFormatting.BOLD)
                : Component.translatable("quest_markdown.formula.title");
        graphics.drawString(font, title, x + 8, y + 7, 0xFFEAF2FA, false);
    }

    @Override
    public boolean keyPressed(Key key) {
        // 填参浮窗打开时优先把按键交给浮窗，避免 Esc/Ctrl+Enter 误关主公式助手
        if (anyModalPanelOpen()) {
            return super.keyPressed(key);
        }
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

    private void rebuildStructures() {
        this.detectedStructures = FormulaStructureParser.findStructures(this.lastText);
        if (this.structurePageOffset >= this.detectedStructures.size()) {
            this.structurePageOffset = 0;
        }
        this.structureChipBar.syncFromDetected();
    }

    // 点击带参模板按钮：打开填参浮窗并在确认时插入光标处（若已有选区则将选中文本预填进首项）
    private void openNewParamForm(StructureKind kind) {
        int savedCursor = this.textBox.cursorPos();
        boolean hadSel = this.textBox.hasSelection();
        MultilineTextBox.StringExtents sel = hadSel ? this.textBox.getSelected() : null;
        String selText = hadSel ? this.textBox.getSelectedText() : "";
        List<String> defaults = (selText != null && !selText.isBlank()) ? List.of(selText.trim()) : List.of();

        this.textBox.setFocused(false);
        FormulaParamModal modal = new FormulaParamModal(
                this,
                kind,
                false,
                defaults,
                2,
                2,
                "bmatrix",
                builtLatex -> {
                    this.textBox.setFocused(true);
                    if (hadSel && sel != null) {
                        this.textBox.setSelecting(false);
                        this.textBox.seekCursor(Whence.ABSOLUTE, sel.start());
                        this.textBox.setSelecting(true);
                        this.textBox.seekCursor(Whence.ABSOLUTE, sel.end());
                        this.textBox.insertText(builtLatex);
                        this.textBox.setSelecting(false);
                    } else {
                        this.textBox.setSelecting(false);
                        this.textBox.seekCursor(Whence.ABSOLUTE, savedCursor);
                        this.textBox.insertText(builtLatex);
                    }
                    this.lastText = this.textBox.getText();
                    rebuildStructures();
                    rebuildPreviewNow();
                },
                () -> this.textBox.setFocused(true)
        );
        int mw = modal.preferredWidth(this.width - 16);
        int mh = modal.preferredHeight(this.height - 12);
        modal.setPosAndSize((this.width - mw) / 2, (this.height - mh) / 2, mw, mh);
        pushModalPanel(modal);
    }

    // 点击「结构快改」里的任意胶囊：打开预填好当前数值的填参浮窗，确定后精准替换该结构对应的字符区间
    private void openEditStructureForm(StructureSpan span) {
        this.textBox.setFocused(false);
        FormulaParamModal modal = new FormulaParamModal(
                this,
                span.kind(),
                true,
                span.fields(),
                span.rows(),
                span.cols(),
                span.matrixEnv(),
                rebuiltLatex -> {
                    String current = this.textBox.getText();
                    int s = Math.max(0, Math.min(span.start(), current.length()));
                    int e = Math.max(s, Math.min(span.end(), current.length()));
                    String updated = current.substring(0, s) + rebuiltLatex + current.substring(e);
                    this.textBox.setText(updated);
                    this.textBox.seekCursor(Whence.ABSOLUTE, s + rebuiltLatex.length());
                    this.textBox.setFocused(true);
                    this.lastText = updated;
                    rebuildStructures();
                    rebuildPreviewNow();
                },
                () -> this.textBox.setFocused(true)
        );
        int mw = modal.preferredWidth(this.width - 16);
        int mh = modal.preferredHeight(this.height - 12);
        modal.setPosAndSize((this.width - mw) / 2, (this.height - mh) / 2, mw, mh);
        pushModalPanel(modal);
    }

    private void insertDirectSnippet(String snippet) {
        this.textBox.setFocused(true);
        this.textBox.insertText(snippet);
        this.lastText = this.textBox.getText();
        rebuildStructures();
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
        rebuildStructures();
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

    // 「结构快改」胶囊横条：自动列出当前公式中的所有分数/矩阵/方程组/求和/积分/根号/上下标，点击直接弹出填参框修改数值
    private final class StructureChipBar extends Widget {
        private record ChipRect(StructureSpan span, int x, int y, int w, int h) {
            boolean hit(int mx, int my) {
                return mx >= x && mx < x + w && my >= y && my < y + h;
            }
        }

        private final List<ChipRect> chipRects = new ArrayList<>();
        private boolean hasPrev;
        private boolean hasNext;
        private int prevX;
        private int nextX;

        private StructureChipBar(Panel parent) {
            super(parent);
        }

        private void syncFromDetected() {
            chipRects.clear();
            hasPrev = false;
            hasNext = false;
            if (width <= 40 || detectedStructures.isEmpty()) {
                return;
            }
            Font font = MarkdownFontManager.bodyFont();
            String prefix = Component.translatable("quest_markdown.formula.struct_bar_label").getString();
            int prefixW = font.width(prefix) + 6;
            int rightReserve = 28;
            int cursorX = prefixW;
            int limitX = width - rightReserve;

            hasPrev = structurePageOffset > 0;
            int i = structurePageOffset;
            while (i < detectedStructures.size()) {
                StructureSpan span = detectedStructures.get(i);
                int cw = Math.min(116, Math.max(36, font.width(span.chipLabel()) + 10));
                if (cursorX + cw > limitX && !chipRects.isEmpty()) {
                    hasNext = true;
                    break;
                }
                chipRects.add(new ChipRect(span, cursorX, 1, Math.min(cw, Math.max(24, limitX - cursorX)), height - 2));
                cursorX += cw + 3;
                i++;
            }
            if (i < detectedStructures.size()) {
                hasNext = true;
            }
            prevX = width - 25;
            nextX = width - 12;
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            // 当宽度变化或首次渲染时刷新胶囊布局
            if (chipRects.isEmpty() && !detectedStructures.isEmpty() && w > 40) {
                syncFromDetected();
            }
            graphics.fill(x, y, x + w, y + h, 0xFF171D27);
            graphics.fill(x, y, x + w, y + 1, 0xFF2D3748);
            graphics.fill(x, y + h - 1, x + w, y + h, 0xFF2D3748);

            Font font = MarkdownFontManager.bodyFont();
            String prefix = Component.translatable("quest_markdown.formula.struct_bar_label").getString();
            graphics.drawString(font, prefix, x + 3, y + Math.max(1, (h - font.lineHeight) / 2), 0xFF8B9AB0, false);

            if (detectedStructures.isEmpty()) {
                String empty = Component.translatable("quest_markdown.formula.struct_bar_empty").getString();
                graphics.drawString(font, empty, x + font.width(prefix) + 8, y + Math.max(1, (h - font.lineHeight) / 2), 0xFF566376, false);
                return;
            }

            int relMx = getMouseX() - x;
            int relMy = getMouseY() - y;
            for (ChipRect rect : chipRects) {
                boolean hovered = isMouseOver() && rect.hit(relMx, relMy);
                int bg = hovered ? 0xFF2C5282 : 0xFF223044;
                int border = hovered ? 0xFF63B3ED : 0xFF3D5270;
                int rx = x + rect.x;
                int ry = y + rect.y;
                graphics.fill(rx, ry, rx + rect.w, ry + rect.h, bg);
                graphics.fill(rx, ry, rx + rect.w, ry + 1, border);
                graphics.fill(rx, ry + rect.h - 1, rx + rect.w, ry + rect.h, border);
                graphics.fill(rx, ry, rx + 1, ry + rect.h, border);
                graphics.fill(rx + rect.w - 1, ry, rx + rect.w, ry + rect.h, border);

                String label = font.plainSubstrByWidth(rect.span.chipLabel(), Math.max(8, rect.w - 6));
                int tw = font.width(label);
                graphics.drawString(
                        font,
                        label,
                        rx + Math.max(2, (rect.w - tw) / 2),
                        ry + Math.max(1, (rect.h - font.lineHeight) / 2),
                        hovered ? 0xFFFFFFFF : 0xFFCDE2FA,
                        false
                );
            }

            if (hasPrev || hasNext) {
                drawArrowBtn(graphics, font, x + prevX, y + 1, 11, h - 2, "‹", hasPrev, isMouseOver() && relMx >= prevX && relMx < prevX + 11);
                drawArrowBtn(graphics, font, x + nextX, y + 1, 11, h - 2, "›", hasNext, isMouseOver() && relMx >= nextX && relMx < nextX + 11);
            }
        }

        private void drawArrowBtn(GuiGraphics graphics, Font font, int x, int y, int w, int h, String ch, boolean enabled, boolean hovered) {
            int bg = enabled ? (hovered ? 0xFF334155 : 0xFF222B38) : 0xFF161B24;
            graphics.fill(x, y, x + w, y + h, bg);
            int color = enabled ? 0xFFEAF2FA : 0xFF475569;
            graphics.drawString(font, ch, x + Math.max(1, (w - font.width(ch)) / 2), y + Math.max(1, (h - font.lineHeight) / 2), color, false);
        }

        @Override
        public void addMouseOverText(TooltipList list) {
            int relMx = getMouseX() - getX();
            int relMy = getMouseY() - getY();
            for (ChipRect rect : chipRects) {
                if (rect.hit(relMx, relMy)) {
                    list.add(Component.translatable("quest_markdown.formula.struct_chip_hint", rect.span.kind().defaultName()));
                    String raw = lastText.substring(
                            Math.max(0, Math.min(rect.span.start(), lastText.length())),
                            Math.max(0, Math.min(rect.span.end(), lastText.length()))
                    );
                    if (raw.length() > 64) {
                        raw = raw.substring(0, 63) + "…";
                    }
                    list.add(Component.literal(raw).withStyle(ChatFormatting.GRAY));
                    return;
                }
            }
        }

        @Override
        public boolean mousePressed(MouseButton button) {
            if (!button.isLeft() || !isMouseOver()) {
                return super.mousePressed(button);
            }
            int relMx = getMouseX() - getX();
            int relMy = getMouseY() - getY();
            if (hasPrev && relMx >= prevX && relMx < prevX + 11) {
                playClickSound();
                structurePageOffset = Math.max(0, structurePageOffset - 1);
                syncFromDetected();
                return true;
            }
            if (hasNext && relMx >= nextX && relMx < nextX + 11) {
                playClickSound();
                structurePageOffset = Math.min(Math.max(0, detectedStructures.size() - 1), structurePageOffset + 1);
                syncFromDetected();
                return true;
            }
            for (ChipRect rect : chipRects) {
                if (rect.hit(relMx, relMy)) {
                    playClickSound();
                    openEditStructureForm(rect.span);
                    return true;
                }
            }
            return super.mousePressed(button);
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
            textBox.setHeight(Math.max(20, height - 6));
            // 必须在拿到真实宽度后再写入初始文本，避免构造期按 0 宽折行导致长公式滚出可视区
            if (!initialTextApplied) {
                initialTextApplied = true;
                textBox.setText(lastText);
                textBox.seekCursor(Whence.ABSOLUTE, 0);
                setScrollY(0.0D);
            }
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
            graphics.drawString(labelFont, header, x + 6, y + 3, 0xFF8B9AB0, false);

            int contentTop = y + 14;
            int contentH = Math.max(12, h - 17);
            int contentW = Math.max(20, w - 12);

            if (previewTexId != null && previewTexW > 0 && previewTexH > 0) {
                float scale = Math.min(1.0F, Math.min(contentW / previewLogicalW, contentH / previewLogicalH));
                int drawW = Math.max(1, Math.round(previewLogicalW * scale));
                int drawH = Math.max(1, Math.round(previewLogicalH * scale));
                int drawX = x + (w - drawW) / 2;
                int drawY = contentTop + Math.max(0, (contentH - drawH) / 2);
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
                RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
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
                if (chip.paramKind() != null) {
                    openNewParamForm(chip.paramKind());
                } else {
                    insertDirectSnippet(chip.directSnippet());
                }
            }
        }

        @Override
        public void addMouseOverText(TooltipList list) {
            list.string(chip.description());
            if (chip.paramKind() == null && !chip.directSnippet().isBlank()) {
                list.add(Component.literal(chip.directSnippet().trim()).withStyle(ChatFormatting.GRAY));
            }
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            boolean isParam = chip.paramKind() != null;
            int bg = isMouseOver()
                    ? (isParam ? 0xFF2E496E : 0xFF334155)
                    : (isParam ? 0xFF24344D : 0xFF252D3B);
            int border = isMouseOver()
                    ? 0xFF58A6FF
                    : (isParam ? 0xFF3E5A80 : 0xFF3A4454);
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
