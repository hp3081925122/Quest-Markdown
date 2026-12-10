package com.quest_markdown.client.markdown;

import dev.ftb.mods.ftbquests.quest.Quest;
import dev.ftb.mods.ftbquests.util.TextUtils;
import dev.ftb.mods.ftbquests.util.component.QuestDescriptionLine;
import dev.ftb.mods.ftbquests.util.component.TextContentLine;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

// 新版 FTB Quests（>= 2101.1.40）描述读取与解析实现。
public final class FtbQuestV41Compat implements FtbQuestCompat {
    @Override
    public List<Component> extractDescriptionComponents(Quest quest) {
        List<Component> result = new ArrayList<>();
        for (QuestDescriptionLine line : quest.getDescription()) {
            if (line instanceof TextContentLine textLine) {
                result.add(textLine.getComponent());
            }
        }
        return result;
    }

    @Override
    public Component parseRawEntryAsComponent(String rawEntry, @Nullable HolderLookup.Provider lookup) {
        return TextUtils.parseRawTextAsComponent(rawEntry, lookup);
    }
}
