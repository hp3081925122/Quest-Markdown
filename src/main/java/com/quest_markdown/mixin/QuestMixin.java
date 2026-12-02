package com.quest_markdown.mixin;

import com.quest_markdown.doc.QuestAutoWidthAccess;
import de.marhali.json5.Json5Object;
import de.marhali.json5.Json5Primitive;
import dev.ftb.mods.ftbquests.quest.Quest;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 持久化记录本模组自动写入的 min_width 与对应的文档路径签名，避免覆盖作者后续手动修改
@Mixin(value = Quest.class, remap = false)
public abstract class QuestMixin implements QuestAutoWidthAccess {
    @Unique
    private static final String NBT_AUTO_WIDTH = "qm_auto_width";

    @Unique
    private static final String NBT_AUTO_DOCS = "qm_auto_docs";

    @Shadow
    private int minWidth;

    @Unique
    private int quest_markdown$autoWidth = 0;

    @Unique
    private String quest_markdown$autoDocs = "";

    @Override
    @Unique
    public void quest_markdown$setMinWidth(int minWidth) {
        this.minWidth = Math.max(0, Math.min(3000, minWidth));
    }

    @Override
    @Unique
    public int quest_markdown$getAutoWidth() {
        return this.quest_markdown$autoWidth;
    }

    @Override
    @Unique
    public void quest_markdown$setAutoWidth(int width) {
        this.quest_markdown$autoWidth = Math.max(0, width);
    }

    @Override
    @Unique
    public String quest_markdown$getAutoDocs() {
        return this.quest_markdown$autoDocs == null ? "" : this.quest_markdown$autoDocs;
    }

    @Override
    @Unique
    public void quest_markdown$setAutoDocs(String docsSignature) {
        this.quest_markdown$autoDocs = docsSignature == null ? "" : docsSignature;
    }

    @Inject(method = "writeData", at = @At("TAIL"))
    private void quest_markdown$writeAutoWidthData(Json5Object data, HolderLookup.Provider provider, CallbackInfo ci) {
        if (this.quest_markdown$autoDocs != null && !this.quest_markdown$autoDocs.isEmpty()) {
            data.addProperty(NBT_AUTO_DOCS, this.quest_markdown$autoDocs);
            if (this.quest_markdown$autoWidth > 0) {
                data.addProperty(NBT_AUTO_WIDTH, this.quest_markdown$autoWidth);
            }
        }
    }

    @Inject(method = "readData", at = @At("TAIL"))
    private void quest_markdown$readAutoWidthData(Json5Object data, HolderLookup.Provider provider, CallbackInfo ci) {
        this.quest_markdown$autoDocs = "";
        this.quest_markdown$autoWidth = 0;
        if (data.has(NBT_AUTO_DOCS)) {
            Json5Primitive docsVal = data.getAsJson5Primitive(NBT_AUTO_DOCS);
            if (docsVal != null) {
                this.quest_markdown$autoDocs = docsVal.getAsString();
            }
        }
        if (data.has(NBT_AUTO_WIDTH)) {
            Json5Primitive widthVal = data.getAsJson5Primitive(NBT_AUTO_WIDTH);
            if (widthVal != null) {
                this.quest_markdown$autoWidth = widthVal.getAsInt();
            }
        }
    }

    @Inject(method = "writeNetData", at = @At("TAIL"))
    private void quest_markdown$writeAutoWidthNetData(RegistryFriendlyByteBuf buffer, CallbackInfo ci) {
        buffer.writeUtf(this.quest_markdown$getAutoDocs(), 1024);
        buffer.writeVarInt(this.quest_markdown$autoWidth);
    }

    @Inject(method = "readNetData", at = @At("TAIL"))
    private void quest_markdown$readAutoWidthNetData(RegistryFriendlyByteBuf buffer, CallbackInfo ci) {
        this.quest_markdown$autoDocs = buffer.readUtf(1024);
        this.quest_markdown$autoWidth = buffer.readVarInt();
    }
}
