package com.quest_markdown.mixin;

import com.quest_markdown.client.gui.FormulaQuickBarWidget;
import dev.ftb.mods.ftblibrary.ui.BaseScreen;
import dev.ftb.mods.ftblibrary.ui.MultilineTextBox;
import dev.ftb.mods.ftblibrary.ui.Panel;
import dev.ftb.mods.ftblibrary.ui.PanelScrollBar;
import dev.ftb.mods.ftbquests.client.gui.MultilineTextEditorScreen;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 在 FTB 多行任务描述编辑器内挂入“已有公式快捷条”，有公式时显示在工具栏下方并自动让出 textBoxPanel 高度，无公式时完全隐藏
@Mixin(value = MultilineTextEditorScreen.class, remap = false)
public abstract class MultilineTextEditorFormulaBarMixin extends BaseScreen {
    @Shadow
    @Final
    private Panel outerPanel;

    @Shadow
    @Final
    private Panel toolbarPanel;

    @Shadow
    @Final
    private Panel textBoxPanel;

    @Shadow
    @Final
    private PanelScrollBar scrollBar;

    @Shadow
    @Final
    private MultilineTextBox textBox;

    @Unique
    private FormulaQuickBarWidget quest_markdown$formulaQuickBar;

    @Inject(method = "addWidgets", at = @At("TAIL"))
    private void quest_markdown$add_formula_quickbar(CallbackInfo ci) {
        if (this.quest_markdown$formulaQuickBar == null) {
            this.quest_markdown$formulaQuickBar = new FormulaQuickBarWidget(
                    this,
                    (MultilineTextEditorScreen) (Object) this
            );
        }
        this.quest_markdown$formulaQuickBar.syncText(this.textBox.getText());
        // 直接挂在屏幕根面板且位于 outerPanel 之后，既不会被 outerPanel.refreshWidgets 清空，又保证悬停公式预览浮窗永远绘制在最顶层
        this.add(this.quest_markdown$formulaQuickBar);
    }

    @Inject(method = "alignWidgets", at = @At("TAIL"))
    private void quest_markdown$align_formula_quickbar(CallbackInfo ci) {
        if (this.quest_markdown$formulaQuickBar == null) {
            return;
        }
        this.quest_markdown$formulaQuickBar.syncText(this.textBox.getText());
        if (this.quest_markdown$formulaQuickBar.hasFormulas()) {
            int barY = this.toolbarPanel.posY + this.toolbarPanel.height + 2;
            int barH = 18;
            this.quest_markdown$formulaQuickBar.setPosAndSize(2, barY, Math.max(40, this.width - 4), barH);
            this.quest_markdown$formulaQuickBar.rebuildChipRects();

            int boxY = barY + barH + 2;
            int boxH = Math.max(40, this.height - boxY - 2);
            this.textBoxPanel.setPosAndSize(2, boxY, Math.max(40, this.width - 18), boxH);
            this.textBoxPanel.alignWidgets();
            this.scrollBar.setPosAndSize(this.width - 14, boxY, 12, Math.max(20, this.height - boxY - 4));
        } else {
            this.quest_markdown$formulaQuickBar.setPosAndSize(0, 0, 0, 0);
        }
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void quest_markdown$sync_formula_quickbar(CallbackInfo ci) {
        if (this.quest_markdown$formulaQuickBar == null || this.textBox == null) {
            return;
        }
        boolean visibilityChanged = this.quest_markdown$formulaQuickBar.syncText(this.textBox.getText());
        if (visibilityChanged) {
            this.alignWidgets();
        }
    }
}
