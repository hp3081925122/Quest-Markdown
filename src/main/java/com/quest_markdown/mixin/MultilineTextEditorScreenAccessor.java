package com.quest_markdown.mixin;

import dev.ftb.mods.ftblibrary.client.gui.widget.MultilineTextBox;
import dev.ftb.mods.ftbquests.client.gui.MultilineTextEditorScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// 读取 FTB Quests 多行任务描述编辑器的文本框控件，用于公式助手读取选区与回填公式
@Mixin(value = MultilineTextEditorScreen.class, remap = false)
public interface MultilineTextEditorScreenAccessor {
    @Accessor("textBox")
    MultilineTextBox quest_markdown$getTextBox();
}
