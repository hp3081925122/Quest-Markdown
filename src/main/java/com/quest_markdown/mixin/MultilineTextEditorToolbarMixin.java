package com.quest_markdown.mixin;

import com.quest_markdown.client.gui.FormulaEditorScreen;
import com.quest_markdown.client.markdown.MarkdownFontManager;
import dev.ftb.mods.ftblibrary.icon.Icon;
import dev.ftb.mods.ftblibrary.ui.BaseScreen;
import dev.ftb.mods.ftblibrary.ui.MultilineTextBox;
import dev.ftb.mods.ftblibrary.ui.Panel;
import dev.ftb.mods.ftblibrary.ui.SimpleTextButton;
import dev.ftb.mods.ftblibrary.ui.Theme;
import dev.ftb.mods.ftblibrary.ui.Widget;
import dev.ftb.mods.ftblibrary.ui.input.MouseButton;
import dev.ftb.mods.ftblibrary.util.TooltipList;
import dev.ftb.mods.ftbquests.client.gui.MultilineTextEditorScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Whence;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 在 FTB Quests 多行任务描述编辑器工具栏中追加“∑”公式助手按钮
@Mixin(targets = "dev.ftb.mods.ftbquests.client.gui.MultilineTextEditorScreen$ToolbarPanel", remap = false)
public abstract class MultilineTextEditorToolbarMixin extends Panel {
    @Unique
    private SimpleTextButton quest_markdown$formulaButton;

    protected MultilineTextEditorToolbarMixin(Panel panel) {
        super(panel);
    }

    @Inject(method = "addWidgets", at = @At("TAIL"))
    private void quest_markdown$add_formula_button(CallbackInfo ci) {
        if (this.quest_markdown$formulaButton == null) {
            this.quest_markdown$formulaButton = new SimpleTextButton(this, Component.literal("∑"), Icon.empty()) {
                @Override
                public void onClicked(MouseButton button) {
                    if (button.isLeft()) {
                        playClickSound();
                        quest_markdown$openFormulaHelper();
                    }
                }

                @Override
                public void addMouseOverText(TooltipList list) {
                    list.add(Component.translatable("quest_markdown.formula.button_tooltip"));
                    list.add(Component.translatable("quest_markdown.formula.button_hint").withStyle(ChatFormatting.GRAY));
                }

                @Override
                public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
                    theme.drawButton(graphics, x, y, w, h, getWidgetType());
                    Font font = MarkdownFontManager.boldFont();
                    String sym = "∑";
                    int tw = font.width(sym);
                    int tx = x + Math.max(1, (w - tw) / 2);
                    int ty = y + Math.max(1, (h - font.lineHeight) / 2);
                    graphics.drawString(font, sym, tx, ty, isMouseOver() ? 0xFF79C0FF : 0xFFEAF2FA, false);
                }
            };
        }
        this.add(this.quest_markdown$formulaButton);
    }

    @Inject(method = "alignWidgets", at = @At("TAIL"))
    private void quest_markdown$align_formula_button(CallbackInfo ci) {
        if (this.quest_markdown$formulaButton == null) {
            return;
        }
        // 将原位于 x=223 的撤销按钮向右顺移 16px，为插入工具组末尾的“∑”按钮腾出位置
        for (Widget widget : this.getWidgets()) {
            if (widget != this.quest_markdown$formulaButton && widget.posX == 223 && widget.posY == 1) {
                widget.setPos(239, 1);
            }
        }
        this.quest_markdown$formulaButton.setPosAndSize(213, 1, 16, 16);
    }

    @Unique
    private void quest_markdown$openFormulaHelper() {
        BaseScreen gui = this.getGui();
        if (!(gui instanceof MultilineTextEditorScreen editorScreen)) {
            return;
        }
        MultilineTextBox textBox = ((MultilineTextEditorScreenAccessor) editorScreen).quest_markdown$getTextBox();
        if (textBox == null) {
            return;
        }

        boolean hadSelection = textBox.hasSelection();
        MultilineTextBox.StringExtents selectedExtents = hadSelection ? textBox.getSelected() : null;
        int savedCursor = textBox.cursorPos();

        // 若当前选中了已有 $...$ 或 $$...$$ 公式，自动剥离外层定界符并载入助手以便直接可视化修改
        String initialFormula = "";
        boolean initialBlock = false;
        if (hadSelection) {
            String selectedText = textBox.getSelectedText();
            if (selectedText != null) {
                String trimmed = selectedText.trim();
                if (trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length() > 4) {
                    initialFormula = trimmed.substring(2, trimmed.length() - 2).trim();
                    initialBlock = true;
                } else if (trimmed.startsWith("$") && trimmed.endsWith("$") && trimmed.length() > 2) {
                    initialFormula = trimmed.substring(1, trimmed.length() - 1).trim();
                    initialBlock = false;
                } else {
                    initialFormula = trimmed;
                }
            }
        }

        FormulaEditorScreen helper = new FormulaEditorScreen(
                editorScreen,
                initialFormula,
                initialBlock,
                (formula, isBlock) -> {
                    String singleLine = formula.replace("\r\n", "\n").replace("\n", " ").trim();
                    String wrapped = isBlock ? ("$$" + singleLine + "$$") : ("$" + singleLine + "$");
                    textBox.setFocused(true);
                    if (hadSelection && selectedExtents != null) {
                        textBox.setSelecting(false);
                        textBox.seekCursor(Whence.ABSOLUTE, selectedExtents.start());
                        textBox.setSelecting(true);
                        textBox.seekCursor(Whence.ABSOLUTE, selectedExtents.end());
                        textBox.insertText(wrapped);
                        textBox.setSelecting(false);
                    } else {
                        textBox.setSelecting(false);
                        textBox.seekCursor(Whence.ABSOLUTE, savedCursor);
                        if (isBlock) {
                            String all = textBox.getText();
                            int pos = Math.max(0, Math.min(savedCursor, all.length()));
                            boolean needLeadingNewline = pos > 0 && all.charAt(pos - 1) != '\n';
                            boolean needTrailingNewline = pos < all.length() && all.charAt(pos) != '\n';
                            wrapped = (needLeadingNewline ? "\n" : "") + wrapped + (needTrailingNewline ? "\n" : "");
                        }
                        textBox.insertText(wrapped);
                    }
                }
        );
        helper.openGui();
    }
}
