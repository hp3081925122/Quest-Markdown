package com.quest_markdown.client;

import com.quest_markdown.client.gui.FormulaEditorLauncher;
import dev.ftb.mods.ftblibrary.client.gui.widget.ContextMenuItem;
import dev.ftb.mods.ftblibrary.client.gui.widget.Panel;
import dev.ftb.mods.ftblibrary.icon.Icons;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import org.hp.hpslib.ftbquests.editor.QuestDescriptionEditorAccess;
import org.hp.hpslib.ftbquests.editor.QuestDescriptionMenuRegistry;

import java.util.List;

// 将 Quest Markdown 的公式助手与文档插入入口注册到 HPSlib 统一工具栏「+ 插入组件」菜单。
public final class QuestMarkdownEditorMenu {
    private QuestMarkdownEditorMenu() {
    }

    public static void clientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            QuestDescriptionMenuRegistry.registerGroupProvider(
                    QuestDescriptionMenuRegistry.StandardGroup.TEXT,
                    "quest_markdown:text",
                    200,
                    QuestMarkdownEditorMenu::collectTextItems
            );
            QuestMarkdownClientWarmup.scheduleStartupWarmup();
        });
    }

    private static void collectTextItems(Panel parent, QuestDescriptionEditorAccess editor, List<ContextMenuItem> items) {
        items.add(new ContextMenuItem(
                Component.translatable("quest_markdown.formula.button_tooltip"),
                Icons.FEATHER,
                button -> FormulaEditorLauncher.openForEditorTextBox(editor.hpslib$getScreen(), null)
        ));
        items.add(new ContextMenuItem(
                Component.translatable("quest_markdown.edit.insert"),
                Icons.BOOK,
                button -> MarkdownEditorActions.openDocumentPicker(
                        parent,
                        tag -> editor.hpslib$insertAtEndOfLine("\n" + tag)
                )
        ));
    }
}
