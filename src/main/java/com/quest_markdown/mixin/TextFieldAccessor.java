package com.quest_markdown.mixin;

import dev.ftb.mods.ftblibrary.client.gui.widget.TextField;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// 读取 FTB Library TextField 的原始文本组件
@Mixin(value = TextField.class, remap = false)
public interface TextFieldAccessor {
    @Accessor("rawText")
    Component quest_markdown$getRawText();
}
