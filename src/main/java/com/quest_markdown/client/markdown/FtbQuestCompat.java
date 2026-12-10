package com.quest_markdown.client.markdown;

import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.mixin.QuestMarkdownMixinPlugin;
import dev.ftb.mods.ftbquests.quest.Quest;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.List;

// 隔离 FTB Quests 1.21.1 旧版（<= 2101.1.39）与新版（>= 2101.1.40）描述 API 差异的轻量适配接口。
public interface FtbQuestCompat {
    List<Component> extractDescriptionComponents(Quest quest);

    Component parseRawEntryAsComponent(String rawEntry, @Nullable HolderLookup.Provider lookup);

    final class Holder {
        private static final FtbQuestCompat INSTANCE = create();

        private Holder() {
        }

        private static FtbQuestCompat create() {
            if (QuestMarkdownMixinPlugin.isFtbV41()) {
                try {
                    Class<?> cls = Class.forName("com.quest_markdown.client.markdown.FtbQuestV41Compat");
                    return (FtbQuestCompat) cls.getDeclaredConstructor().newInstance();
                } catch (Throwable throwable) {
                    QuestMarkdown.LOGGER.error("Failed to instantiate FtbQuestV41Compat, falling back to legacy compat", throwable);
                }
            }
            return new FtbQuestLegacyCompat();
        }
    }

    static FtbQuestCompat current() {
        return Holder.INSTANCE;
    }
}
