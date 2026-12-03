package com.quest_markdown.mixin;

import com.quest_markdown.client.gui.FormulaEditorLauncher;
import com.quest_markdown.client.markdown.MarkdownFontManager;
import dev.ftb.mods.ftblibrary.client.gui.input.MouseButton;
import dev.ftb.mods.ftblibrary.client.gui.theme.Theme;
import dev.ftb.mods.ftblibrary.client.gui.widget.BaseScreen;
import dev.ftb.mods.ftblibrary.client.gui.widget.Panel;
import dev.ftb.mods.ftblibrary.client.gui.widget.SimpleTextButton;
import dev.ftb.mods.ftblibrary.client.gui.widget.Widget;
import dev.ftb.mods.ftblibrary.icon.Icon;
import dev.ftb.mods.ftblibrary.util.TooltipList;
import dev.ftb.mods.ftbquests.client.gui.MultilineTextEditorScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 在 FTB Quests 多行任务描述编辑器工具栏中追加“∑”公式助手按钮（支持选区编辑、光标所在公式自动识别与新公式填参插入）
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
                        BaseScreen gui = this.getGui();
                        if (gui instanceof MultilineTextEditorScreen editorScreen) {
                            FormulaEditorLauncher.openForEditorTextBox(editorScreen, null);
                        }
                    }
                }

                @Override
                public void addMouseOverText(TooltipList list) {
                    list.add(Component.translatable("quest_markdown.formula.button_tooltip"));
                    list.add(Component.translatable("quest_markdown.formula.button_hint").withStyle(ChatFormatting.GRAY));
                }

                @Override
                public void draw(GuiGraphicsExtractor graphics, Theme theme, int x, int y, int w, int h) {
                    theme.drawButton(graphics, x, y, w, h, getWidgetType());
                    Font font = MarkdownFontManager.boldFont();
                    Component sym = MarkdownFontManager.isModernUiTextEngineActive()
                            ? Component.literal("∑").withStyle(ChatFormatting.BOLD)
                            : Component.literal("∑");
                    int tw = font.width(sym);
                    int tx = x + Math.max(1, (w - tw) / 2);
                    int ty = y + Math.max(1, (h - font.lineHeight) / 2);
                    graphics.text(font, sym, tx, ty, isMouseOver() ? 0xFF79C0FF : 0xFFEAF2FA, false);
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
        // 26.1.2 中 {} 位于 x=213、撤销位于 x=239：将“∑”放在 x=229 并将右侧非取消按钮顺移 16px，同时兼容与 Quest Enhance 共存
        int rightEdgeGuard = this.width - 24;
        for (Widget widget : this.getWidgets()) {
            if (widget != this.quest_markdown$formulaButton
                    && widget.posY == 1
                    && widget.posX >= 229
                    && widget.posX < rightEdgeGuard) {
                widget.setPos(widget.posX + 16, 1);
            }
        }
        this.quest_markdown$formulaButton.setPosAndSize(229, 1, 16, 16);
    }
}
