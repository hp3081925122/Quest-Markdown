package com.quest_markdown.client;

import com.quest_markdown.doc.MarkdownDocumentReference;
import dev.ftb.mods.ftblibrary.client.config.editable.EditableString;
import dev.ftb.mods.ftblibrary.client.config.gui.EditStringConfigOverlay;
import dev.ftb.mods.ftblibrary.client.gui.widget.BaseScreen;
import dev.ftb.mods.ftblibrary.client.gui.widget.ContextMenuItem;
import dev.ftb.mods.ftblibrary.client.gui.widget.Panel;
import dev.ftb.mods.ftblibrary.icon.Icons;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import dev.ftb.mods.ftbquests.net.EditObjectMessage;
import dev.ftb.mods.ftbquests.quest.Quest;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

// 在任务详情编辑菜单中提供“插入 Markdown 文档”入口，支持从配置目录选择或手动输入路径
public final class MarkdownEditorActions {
    private MarkdownEditorActions() {
    }

    public static void addInsertMenuItem(
            ViewQuestPanel panel,
            List<ContextMenuItem> menuItems,
            Consumer<String> appendTag
    ) {
        menuItems.add(new ContextMenuItem(
                Component.translatable("quest_markdown.edit.insert"),
                Icons.BOOK,
                button -> openDocumentPicker(panel, appendTag)
        ));
    }

    public static void openDocumentPicker(Panel panel, Consumer<String> appendTag) {
        ClientMarkdownCache.requestDocumentList(documents -> {
            BaseScreen gui = panel.getGui();
            if (gui == null) {
                return;
            }
            List<ContextMenuItem> items = new ArrayList<>();
            items.add(new ContextMenuItem(
                    Component.translatable("quest_markdown.edit.manual_path"),
                    Icons.ADD,
                    button -> openManualPathInput(panel, appendTag)
            ));
            if (documents.isEmpty()) {
                items.add(new ContextMenuItem(
                        Component.translatable("quest_markdown.edit.empty"),
                        Icons.INFO,
                        null
                ));
            } else {
                items.add(ContextMenuItem.SEPARATOR);
                for (String docPath : documents) {
                    items.add(new ContextMenuItem(
                            Component.literal(docPath),
                            Icons.BOOK,
                            button -> appendTag.accept(MarkdownDocumentReference.formatTag(docPath))
                    ));
                }
            }
            gui.openContextMenu(items);
        });
    }

    private static void openManualPathInput(Panel panel, Consumer<String> appendTag) {
        BaseScreen gui = panel.getGui();
        if (gui == null) {
            return;
        }
        EditableString config = new EditableString();
        config.setValue("example.md");
        EditStringConfigOverlay<String> overlay = new EditStringConfigOverlay<>(
                gui,
                config,
                accepted -> {
                    if (accepted) {
                        Optional<String> sanitized = MarkdownDocumentReference.sanitizeRelativePath(config.getValue());
                        sanitized.ifPresent(path -> appendTag.accept(MarkdownDocumentReference.formatTag(path)));
                    }
                    gui.openGui();
                },
                Component.translatable("quest_markdown.edit.path_title")
        ).atMousePosition();
        overlay.setWidth(200);
        overlay.setExtraZlevel(600);
        gui.pushModalPanel(overlay);
    }

    public static void syncEditedQuest(Quest quest) {
        EditObjectMessage.sendToServer(quest);
    }
}
