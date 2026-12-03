package com.quest_markdown.client.gui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.markdown.FormulaStructureParser;
import com.quest_markdown.client.markdown.FormulaStructureParser.StructureKind;
import com.quest_markdown.client.markdown.LatexMathRenderer;
import com.quest_markdown.client.markdown.MarkdownFontManager;
import com.quest_markdown.client.markdown.RenderedImageCache;
import dev.ftb.mods.ftblibrary.icon.Icon;
import dev.ftb.mods.ftblibrary.ui.ModalPanel;
import dev.ftb.mods.ftblibrary.ui.Panel;
import dev.ftb.mods.ftblibrary.ui.SimpleTextButton;
import dev.ftb.mods.ftblibrary.ui.TextBox;
import dev.ftb.mods.ftblibrary.ui.Theme;
import dev.ftb.mods.ftblibrary.ui.input.Key;
import dev.ftb.mods.ftblibrary.ui.input.MouseButton;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

// 公式参数填值浮窗：用于新建带参公式模板或点击结构快改胶囊直接修改数值，支持 Tab 切换输入框、回车确认与实时缩略预览
public final class FormulaParamModal extends ModalPanel {
    private static final AtomicInteger MODAL_PREVIEW_COUNTER = new AtomicInteger(0);
    private static final int[][] MATRIX_PRESETS = {{2, 2}, {2, 3}, {3, 2}, {3, 3}};

    private final StructureKind kind;
    private final boolean editExisting;
    private final Consumer<String> onAccept;
    private final Runnable onCancel;

    private int matrixRows;
    private int matrixCols;
    private String matrixEnv;
    private final List<String> fieldLabels = new ArrayList<>();
    private final List<String> fieldValues = new ArrayList<>();
    private final List<ParamTextBox> inputBoxes = new ArrayList<>();

    private final List<SmallToggleButton> matrixSizeButtons = new ArrayList<>();
    @Nullable
    private SmallToggleButton matrixBracketButton;
    @Nullable
    private SmallToggleButton addRowButton;
    @Nullable
    private SmallToggleButton removeRowButton;
    private ModalActionButton confirmButton;
    private ModalActionButton cancelButton;

    // 浮窗内实时缩略预览纹理
    private boolean previewDirty = true;
    private long lastEditMs = 0L;
    @Nullable
    private ResourceLocation previewTexId;
    private int previewTexW;
    private int previewTexH;
    private float previewLogicalW;
    private float previewLogicalH;

    public FormulaParamModal(
            Panel parent,
            StructureKind kind,
            boolean editExisting,
            List<String> initialValues,
            int initialRows,
            int initialCols,
            String initialMatrixEnv,
            Consumer<String> onAccept,
            Runnable onCancel
    ) {
        super(parent);
        this.kind = kind;
        this.editExisting = editExisting;
        this.onAccept = onAccept;
        this.onCancel = onCancel;
        this.matrixRows = Math.max(1, Math.min(4, initialRows > 0 ? initialRows : 2));
        this.matrixCols = Math.max(1, Math.min(4, initialCols > 0 ? initialCols : 2));
        this.matrixEnv = (initialMatrixEnv == null || initialMatrixEnv.isBlank()) ? "bmatrix" : initialMatrixEnv;

        initFieldsFromInitial(initialValues);
        setExtraZlevel(220);
    }

    private void initFieldsFromInitial(List<String> initialValues) {
        this.fieldLabels.clear();
        this.fieldValues.clear();
        switch (kind) {
            case FRAC -> {
                fieldLabels.add("分子");
                fieldLabels.add("分母");
                fieldValues.add(valOr(initialValues, 0, "1"));
                fieldValues.add(valOr(initialValues, 1, "x"));
            }
            case POW -> {
                fieldLabels.add("上标 / 指数");
                fieldValues.add(valOr(initialValues, 0, "2"));
            }
            case SUB -> {
                fieldLabels.add("下标");
                fieldValues.add(valOr(initialValues, 0, "1"));
            }
            case SQRT -> {
                fieldLabels.add("根号内表达式");
                fieldLabels.add("根次（可留空，默认平方根）");
                fieldValues.add(valOr(initialValues, 0, "x"));
                fieldValues.add(valOr(initialValues, 1, ""));
            }
            case SUM -> {
                fieldLabels.add("下限（如 i=1）");
                fieldLabels.add("上限（如 n）");
                fieldLabels.add("通项（可留空）");
                fieldValues.add(valOr(initialValues, 0, "i=1"));
                fieldValues.add(valOr(initialValues, 1, "n"));
                fieldValues.add(valOr(initialValues, 2, ""));
            }
            case INT -> {
                fieldLabels.add("下限（如 a）");
                fieldLabels.add("上限（如 b）");
                fieldLabels.add("被积式（可留空）");
                fieldValues.add(valOr(initialValues, 0, "a"));
                fieldValues.add(valOr(initialValues, 1, "b"));
                fieldValues.add(valOr(initialValues, 2, editExisting ? "" : "f(x)\\,dx"));
            }
            case MATRIX -> {
                int total = matrixRows * matrixCols;
                for (int r = 0; r < matrixRows; r++) {
                    for (int c = 0; c < matrixCols; c++) {
                        int idx = r * matrixCols + c;
                        fieldLabels.add((r + 1) + "," + (c + 1));
                        String def = (r == c) ? "1" : "0";
                        fieldValues.add(idx < initialValues.size() ? initialValues.get(idx) : def);
                    }
                }
            }
            case CASES -> {
                int count = Math.max(2, Math.min(5, initialValues.isEmpty() ? 2 : initialValues.size()));
                for (int i = 0; i < count; i++) {
                    fieldLabels.add("条件/方程 " + (i + 1));
                    String fallback = i == 0 ? "x + y = 0" : (i == 1 ? "x - y = 2" : "");
                    fieldValues.add(i < initialValues.size() ? initialValues.get(i) : fallback);
                }
            }
        }
    }

    private static String valOr(List<String> list, int idx, String fallback) {
        if (list == null || idx < 0 || idx >= list.size()) {
            return fallback;
        }
        String v = list.get(idx);
        return v == null ? fallback : v;
    }

    @Override
    public void addWidgets() {
        inputBoxes.clear();
        matrixSizeButtons.clear();
        matrixBracketButton = null;
        addRowButton = null;
        removeRowButton = null;

        if (kind == StructureKind.MATRIX) {
            for (int[] preset : MATRIX_PRESETS) {
                int r = preset[0];
                int c = preset[1];
                SmallToggleButton btn = new SmallToggleButton(
                        this,
                        r + "×" + c,
                        () -> matrixRows == r && matrixCols == c,
                        () -> resizeMatrix(r, c)
                );
                matrixSizeButtons.add(btn);
                add(btn);
            }
            matrixBracketButton = new SmallToggleButton(
                    this,
                    "",
                    () -> "bmatrix".equals(matrixEnv),
                    this::toggleMatrixBracket
            ) {
                @Override
                protected String dynamicLabel() {
                    return "bmatrix".equals(matrixEnv) ? "[方括号]" : "(圆括号)";
                }
            };
            add(matrixBracketButton);
        } else if (kind == StructureKind.CASES) {
            addRowButton = new SmallToggleButton(this, "+ 加一行", () -> false, this::addCasesRow);
            removeRowButton = new SmallToggleButton(this, "- 删一行", () -> false, this::removeCasesRow);
            add(addRowButton);
            add(removeRowButton);
        }

        for (int i = 0; i < fieldValues.size(); i++) {
            int idx = i;
            ParamTextBox box = new ParamTextBox(this, idx);
            box.setText(fieldValues.get(idx), false);
            box.moveCursorToEnd(false);
            if (idx < fieldLabels.size()) {
                box.ghostText = fieldLabels.get(idx);
            }
            inputBoxes.add(box);
            add(box);
        }

        if (!inputBoxes.isEmpty()) {
            inputBoxes.get(0).setFocused(true);
        }

        confirmButton = new ModalActionButton(
                this,
                Component.translatable(editExisting ? "quest_markdown.formula.param_apply" : "quest_markdown.formula.param_insert"),
                0xFF246A46,
                0xFF2E8557,
                this::confirm
        );
        cancelButton = new ModalActionButton(
                this,
                Component.translatable("quest_markdown.formula.cancel"),
                0xFF6A2A2E,
                0xFF84353A,
                this::cancel
        );
        add(confirmButton);
        add(cancelButton);
        rebuildPreviewNow();
    }

    @Override
    public void alignWidgets() {
        int pad = 8;
        int innerW = width - pad * 2;
        int cursorY = 24;

        if (kind == StructureKind.MATRIX) {
            int bx = pad;
            for (SmallToggleButton btn : matrixSizeButtons) {
                btn.setPosAndSize(bx, cursorY, 30, 14);
                bx += 33;
            }
            if (matrixBracketButton != null) {
                matrixBracketButton.setPosAndSize(width - pad - 54, cursorY, 54, 14);
            }
            cursorY += 18;

            int gapX = 4;
            int gapY = 3;
            int cellW = Math.max(24, (innerW - gapX * (matrixCols - 1)) / matrixCols);
            int cellH = 15;
            for (int r = 0; r < matrixRows; r++) {
                for (int c = 0; c < matrixCols; c++) {
                    int idx = r * matrixCols + c;
                    if (idx < inputBoxes.size()) {
                        inputBoxes.get(idx).setPosAndSize(pad + c * (cellW + gapX), cursorY + r * (cellH + gapY), cellW, cellH);
                    }
                }
            }
        } else if (kind == StructureKind.CASES) {
            if (addRowButton != null) {
                addRowButton.setPosAndSize(pad, cursorY, 50, 14);
            }
            if (removeRowButton != null) {
                removeRowButton.setPosAndSize(pad + 54, cursorY, 50, 14);
            }
            cursorY += 18;
            int rowH = 15;
            int gapY = 3;
            for (int i = 0; i < inputBoxes.size(); i++) {
                inputBoxes.get(i).setPosAndSize(pad, cursorY + i * (rowH + gapY), innerW, rowH);
            }
        } else {
            int rowH = 15;
            int labelH = 10;
            for (int i = 0; i < inputBoxes.size(); i++) {
                cursorY += labelH;
                inputBoxes.get(i).setPosAndSize(pad, cursorY, innerW, rowH);
                cursorY += rowH + 4;
            }
        }

        int btnY = height - 22;
        cancelButton.setPosAndSize(width - pad - 60, btnY, 60, 16);
        confirmButton.setPosAndSize(width - pad - 60 - 6 - 84, btnY, 84, 16);
    }

    public int preferredWidth(int maxW) {
        return Math.min(maxW, kind == StructureKind.MATRIX ? 268 : 254);
    }

    public int preferredHeight(int maxH) {
        int contentH = switch (kind) {
            case MATRIX -> 24 + 18 + matrixRows * 18 + 44 + 26;
            case CASES -> 24 + 18 + fieldValues.size() * 18 + 38 + 26;
            default -> 24 + fieldValues.size() * 29 + 44 + 26;
        };
        return Math.min(maxH, Math.max(122, contentH));
    }

    @Override
    public void tick() {
        super.tick();
        if (previewDirty && System.currentTimeMillis() - lastEditMs >= 90L) {
            rebuildPreviewNow();
        }
    }

    @Override
    public void drawBackground(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
        // 半透明遮罩铺满整个游戏窗口，突出浮窗层级
        int screenW = getScreen() != null ? getScreen().getGuiScaledWidth() : w;
        int screenH = getScreen() != null ? getScreen().getGuiScaledHeight() : h;
        graphics.fill(0, 0, screenW, screenH, 0x88000000);

        graphics.fill(x, y, x + w, y + h, 0xF81E2430);
        graphics.fill(x, y, x + w, y + 1, 0xFF58A6FF);
        graphics.fill(x, y + h - 1, x + w, y + h, 0xFF58A6FF);
        graphics.fill(x, y, x + 1, y + h, 0xFF58A6FF);
        graphics.fill(x + w - 1, y, x + w, y + h, 0xFF58A6FF);

        graphics.fill(x + 1, y + 1, x + w - 1, y + 20, 0xFF283244);
        graphics.fill(x + 1, y + 20, x + w - 1, y + 21, 0xFF3E4C63);

        Font bold = MarkdownFontManager.boldFont();
        String rawTitle = (editExisting ? "修改 " : "插入 ") + kind.defaultName();
        Component title = MarkdownFontManager.isModernUiTextEngineActive()
                ? Component.literal(rawTitle).withStyle(ChatFormatting.BOLD)
                : Component.literal(rawTitle);
        graphics.drawString(bold, title, x + 8, y + 6, 0xFFF0F6FC, false);

        // 非网格模式绘制各输入框上方小标签
        if (kind != StructureKind.MATRIX && kind != StructureKind.CASES) {
            Font body = MarkdownFontManager.bodyFont();
            int cursorY = y + 24;
            for (int i = 0; i < fieldLabels.size(); i++) {
                graphics.drawString(body, fieldLabels.get(i), x + 8, cursorY, 0xFF9FB0C7, false);
                cursorY += 29;
            }
        }

        // 浮窗底部缩略实时预览框
        int previewBottom = y + h - 26;
        int previewTop = Math.max(y + 44, previewBottom - 36);
        int px = x + 8;
        int pw = w - 16;
        int ph = Math.max(18, previewBottom - previewTop);
        graphics.fill(px, previewTop, px + pw, previewBottom, 0xFF121720);
        graphics.fill(px, previewTop, px + pw, previewTop + 1, 0xFF334155);
        graphics.fill(px, previewBottom - 1, px + pw, previewBottom, 0xFF334155);
        graphics.fill(px, previewTop, px + 1, previewBottom, 0xFF334155);
        graphics.fill(px + pw - 1, previewTop, px + pw, previewBottom, 0xFF334155);

        if (previewTexId != null && previewTexW > 0 && previewTexH > 0) {
            float maxW = Math.max(16.0F, pw - 8.0F);
            float maxH = Math.max(12.0F, ph - 4.0F);
            float scale = Math.min(1.0F, Math.min(maxW / previewLogicalW, maxH / previewLogicalH));
            int drawW = Math.max(1, Math.round(previewLogicalW * scale));
            int drawH = Math.max(1, Math.round(previewLogicalH * scale));
            int drawX = px + (pw - drawW) / 2;
            int drawY = previewTop + Math.max(0, (ph - drawH) / 2);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            graphics.blit(previewTexId, drawX, drawY, drawW, drawH, 0.0F, 0.0F, previewTexW, previewTexH, previewTexW, previewTexH);
        }
    }

    @Override
    public boolean keyPressed(Key key) {
        if (key.esc()) {
            cancel();
            return true;
        }
        return super.keyPressed(key);
    }

    @Override
    public void onClosed() {
        releasePreview();
        super.onClosed();
    }

    private void syncValuesFromBoxes() {
        fieldValues.clear();
        for (ParamTextBox box : inputBoxes) {
            fieldValues.add(box.getText());
        }
    }

    private void resizeMatrix(int newRows, int newCols) {
        syncValuesFromBoxes();
        List<String> oldVals = new ArrayList<>(fieldValues);
        int oldRows = this.matrixRows;
        int oldCols = this.matrixCols;
        this.matrixRows = newRows;
        this.matrixCols = newCols;

        fieldLabels.clear();
        fieldValues.clear();
        for (int r = 0; r < newRows; r++) {
            for (int c = 0; c < newCols; c++) {
                fieldLabels.add((r + 1) + "," + (c + 1));
                if (r < oldRows && c < oldCols) {
                    int oldIdx = r * oldCols + c;
                    fieldValues.add(oldIdx < oldVals.size() ? oldVals.get(oldIdx) : "0");
                } else {
                    fieldValues.add(r == c ? "1" : "0");
                }
            }
        }
        recenterAndRefresh();
    }

    private void toggleMatrixBracket() {
        this.matrixEnv = "bmatrix".equals(this.matrixEnv) ? "pmatrix" : "bmatrix";
        rebuildPreviewNow();
    }

    private void addCasesRow() {
        if (fieldValues.size() >= 5) {
            return;
        }
        syncValuesFromBoxes();
        fieldValues.add("");
        fieldLabels.add("条件/方程 " + fieldValues.size());
        recenterAndRefresh();
    }

    private void removeCasesRow() {
        if (fieldValues.size() <= 1) {
            return;
        }
        syncValuesFromBoxes();
        fieldValues.remove(fieldValues.size() - 1);
        if (!fieldLabels.isEmpty()) {
            fieldLabels.remove(fieldLabels.size() - 1);
        }
        recenterAndRefresh();
    }

    private void recenterAndRefresh() {
        if (getParent() != null) {
            int nw = preferredWidth(getParent().width - 16);
            int nh = preferredHeight(getParent().height - 12);
            setPosAndSize((getParent().width - nw) / 2, (getParent().height - nh) / 2, nw, nh);
        }
        refreshWidgets();
        rebuildPreviewNow();
    }

    private String buildCurrentLatex() {
        syncValuesFromBoxes();
        return FormulaStructureParser.buildLatex(kind, fieldValues, matrixRows, matrixCols, matrixEnv);
    }

    private void rebuildPreviewNow() {
        this.previewDirty = false;
        releasePreview();
        String latex = buildCurrentLatex();
        // 单独预览上标/下标时补一个灰色占位底数，便于作者直观看到位置效果
        String previewLatex = switch (kind) {
            case POW -> "x" + latex;
            case SUB -> "x" + latex;
            default -> latex;
        };
        RenderedImageCache.RenderOutput out = LatexMathRenderer.renderPreviewOutput(previewLatex, true);
        if (out.errorMessage() != null || out.image() == null) {
            return;
        }
        BufferedImage img = out.image();
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getTextureManager() == null) {
            return;
        }
        NativeImage nativeImage = RenderedImageCache.toNativeImage(img);
        DynamicTexture dyn = new DynamicTexture(nativeImage);
        dyn.setFilter(true, false);
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(
                QuestMarkdown.MOD_ID,
                "formula_param_preview/" + MODAL_PREVIEW_COUNTER.incrementAndGet()
        );
        mc.getTextureManager().register(id, dyn);
        this.previewTexId = id;
        this.previewTexW = img.getWidth();
        this.previewTexH = img.getHeight();
        float scale = Math.max(1.0F, out.scale());
        this.previewLogicalW = previewTexW / scale;
        this.previewLogicalH = previewTexH / scale;
    }

    private void releasePreview() {
        if (previewTexId != null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getTextureManager() != null) {
                mc.getTextureManager().release(previewTexId);
            }
            previewTexId = null;
            previewTexW = 0;
            previewTexH = 0;
        }
    }

    private void focusNextBox(int currentIdx) {
        if (inputBoxes.isEmpty()) {
            return;
        }
        inputBoxes.get(currentIdx).setFocused(false);
        int next = (currentIdx + 1) % inputBoxes.size();
        ParamTextBox target = inputBoxes.get(next);
        target.setFocused(true);
        target.moveCursorToEnd(false);
    }

    private void confirm() {
        String built = buildCurrentLatex();
        releasePreview();
        if (getGui() != null) {
            getGui().closeModalPanel(this);
        }
        onAccept.accept(built);
    }

    private void cancel() {
        releasePreview();
        if (getGui() != null) {
            getGui().closeModalPanel(this);
        }
        onCancel.run();
    }

    private final class ParamTextBox extends TextBox {
        private final int boxIndex;

        private ParamTextBox(Panel panel, int boxIndex) {
            super(panel);
            this.boxIndex = boxIndex;
            this.charLimit = 128;
        }

        @Override
        public void onTextChanged() {
            previewDirty = true;
            lastEditMs = System.currentTimeMillis();
        }

        @Override
        public void onTabPressed() {
            focusNextBox(boxIndex);
        }

        @Override
        public void onEnterPressed() {
            confirm();
        }

        @Override
        public boolean keyPressed(Key key) {
            if (key.esc()) {
                cancel();
                return true;
            }
            return super.keyPressed(key);
        }

        @Override
        public boolean mousePressed(MouseButton button) {
            boolean hit = isMouseOver();
            if (hit) {
                for (ParamTextBox other : inputBoxes) {
                    if (other != this) {
                        other.setFocused(false);
                    }
                }
            }
            return super.mousePressed(button);
        }

        @Override
        public void drawTextBox(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            graphics.fill(x, y, x + w, y + h, 0xFF0F141C);
            int border = isFocused() ? 0xFF58A6FF : 0xFF3A4557;
            graphics.fill(x, y, x + w, y + 1, border);
            graphics.fill(x, y + h - 1, x + w, y + h, border);
            graphics.fill(x, y, x + 1, y + h, border);
            graphics.fill(x + w - 1, y, x + w, y + h, border);
        }
    }

    private static class SmallToggleButton extends SimpleTextButton {
        private final String fixedLabel;
        private final java.util.function.BooleanSupplier activeSupplier;
        private final Runnable onClick;

        private SmallToggleButton(Panel parent, String label, java.util.function.BooleanSupplier activeSupplier, Runnable onClick) {
            super(parent, Component.literal(label), Icon.empty());
            this.fixedLabel = label;
            this.activeSupplier = activeSupplier;
            this.onClick = onClick;
        }

        protected String dynamicLabel() {
            return fixedLabel;
        }

        @Override
        public void onClicked(MouseButton button) {
            if (button.isLeft()) {
                playClickSound();
                onClick.run();
            }
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            boolean active = activeSupplier.getAsBoolean();
            int bg = active ? 0xFF2B6CB0 : (isMouseOver() ? 0xFF364255 : 0xFF252E3D);
            int border = active ? 0xFF63B3ED : 0xFF475569;
            graphics.fill(x, y, x + w, y + h, bg);
            graphics.fill(x, y, x + w, y + 1, border);
            graphics.fill(x, y + h - 1, x + w, y + h, border);
            graphics.fill(x, y, x + 1, y + h, border);
            graphics.fill(x + w - 1, y, x + w, y + h, border);

            Font font = MarkdownFontManager.bodyFont();
            String label = dynamicLabel();
            int tw = font.width(label);
            graphics.drawString(font, label, x + Math.max(1, (w - tw) / 2), y + Math.max(1, (h - font.lineHeight) / 2), 0xFFFFFFFF, false);
        }
    }

    private static final class ModalActionButton extends SimpleTextButton {
        private final Component label;
        private final int normalBg;
        private final int hoverBg;
        private final Runnable action;

        private ModalActionButton(Panel parent, Component label, int normalBg, int hoverBg, Runnable action) {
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
            graphics.drawString(font, label, x + Math.max(2, (w - tw) / 2), y + Math.max(1, (h - font.lineHeight) / 2), 0xFFFFFFFF, false);
        }
    }
}
