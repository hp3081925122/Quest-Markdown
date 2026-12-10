package com.quest_markdown.client.markdown;

import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.util.TextUtils;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.List;

// 旧版 FTB Quests（<= 2101.1.39）描述读取与解析实现。
public final class FtbQuestLegacyCompat implements FtbQuestCompat {
    @Override
    public List<Component> extractDescriptionComponents(Quest quest) {
        return quest.getDescription();
    }

    @Override
    public Component parseRawEntryAsComponent(String rawEntry, @Nullable HolderLookup.Provider lookup) {
        return TextUtils.parseRawText(rawEntry, lookup);
    }
}
