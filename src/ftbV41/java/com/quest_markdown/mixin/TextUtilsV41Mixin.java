package com.quest_markdown.mixin;

import com.quest_markdown.doc.MarkdownDocumentReference;
import dev.ftb.mods.ftbquests.util.TextUtils;
import dev.ftb.mods.ftbquests.util.component.QuestDescriptionLine;
import dev.ftb.mods.ftbquests.util.component.TextContentLine;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

// 仅在新版 FTB Quests（>= 2101.1.40）客户端启用：
// 避免新版 TextUtils.parseRawText 将 {quest_markdown:...} / {md:...} 误判为非法 JSON 而在编辑器实时预览（PreviewPanel）中报红字 <Error>；
// 任务详情页仍通过原始描述行展开完整 Markdown 内容。
@Mixin(value = TextUtils.class, remap = false)
public abstract class TextUtilsV41Mixin {
    @Inject(method = "parseRawText", at = @At("HEAD"), cancellable = true)
    private static void quest_markdown$parse_markdown_tag_preview(
            String raw,
            HolderLookup.Provider provider,
            CallbackInfoReturnable<QuestDescriptionLine> callbackInfo
    ) {
        if (raw == null) {
            return;
        }
        String trimmed = raw.trim();
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            return;
        }
        Optional<String> docPath = MarkdownDocumentReference.parse(trimmed);
        if (docPath.isPresent()) {
            callbackInfo.setReturnValue(new TextContentLine(
                    Component.literal("[Markdown] " + docPath.get()).withStyle(ChatFormatting.AQUA)
            ));
        }
    }
}
