package com.quest_markdown.client.gui;

import com.quest_markdown.client.MarkdownEditorActions;
import com.quest_markdown.client.markdown.FormulaStructureParser;
import com.quest_markdown.client.markdown.FormulaStructureParser.FormulaOccurrence;
import dev.ftb.mods.ftblibrary.ui.BaseScreen;
import dev.ftb.mods.ftblibrary.ui.MultilineTextBox;
import dev.ftb.mods.ftbquests.client.gui.MultilineTextEditorScreen;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import dev.ftb.mods.ftbquests.quest.Quest;
import com.quest_markdown.mixin.MultilineTextEditorScreenAccessor;
import net.minecraft.client.gui.components.Whence;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

// 统一调度 LaTeX 公式助手的打开与回写逻辑：支持多行编辑器选区/光标自动定位/公式快捷栏直编，以及任务详情页右键直编
public final class FormulaEditorLauncher {
    private FormulaEditorLauncher() {
    }

    // 在 FTB 多行任务描述编辑器中打开公式助手：
    // 1. 若指定了 explicitTarget（例如点击顶部“已有公式快捷条”），直接二次编辑并精准替换该区间；
    // 2. 否则若当前有文本选区，编辑并替换选区；
    // 3. 否则若光标停在某条已有 $...$ / $$...$$ 公式内部，自动识别该公式并原位替换；
    // 4. 否则在光标处插入新公式（块级公式自动补独立换行）。
    public static void openForEditorTextBox(
            MultilineTextEditorScreen editorScreen,
            @Nullable FormulaOccurrence explicitTarget
    ) {
        MultilineTextBox textBox = ((MultilineTextEditorScreenAccessor) editorScreen).quest_markdown$getTextBox();
        if (textBox == null) {
            return;
        }

        String fullText = textBox.getText();
        int savedCursor = textBox.cursorPos();

        int replaceStart = -1;
        int replaceEnd = -1;
        String initialFormula = "";
        boolean initialBlock = false;

        if (explicitTarget != null) {
            replaceStart = explicitTarget.start();
            replaceEnd = explicitTarget.end();
            initialFormula = explicitTarget.latex();
            initialBlock = explicitTarget.blockMode();
        } else if (textBox.hasSelection()) {
            MultilineTextBox.StringExtents sel = textBox.getSelected();
            replaceStart = sel.start();
            replaceEnd = sel.end();
            String selectedText = textBox.getSelectedText();
            if (selectedText != null) {
                String trimmed = selectedText.trim();
                if (trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length() > 4) {
                    initialFormula = trimmed.substring(2, trimmed.length() - 2).trim();
                    initialBlock = true;
                } else if (trimmed.startsWith("$") && trimmed.endsWith("$") && trimmed.length() > 2) {
                    initialFormula = trimmed.substring(1, trimmed.length() - 1).trim();
                    initialBlock = false;
                } else {
                    initialFormula = trimmed;
                }
            }
        } else {
            FormulaOccurrence underCursor = FormulaStructureParser.findFormulaAtCursor(fullText, savedCursor);
            if (underCursor != null) {
                replaceStart = underCursor.start();
                replaceEnd = underCursor.end();
                initialFormula = underCursor.latex();
                initialBlock = underCursor.blockMode();
            }
        }

        final int finalStart = replaceStart;
        final int finalEnd = replaceEnd;

        FormulaEditorScreen helper = new FormulaEditorScreen(
                editorScreen,
                initialFormula,
                initialBlock,
                (formula, isBlock) -> {
                    String singleLine = formula.replace("\r\n", "\n").replace("\n", " ").trim();
                    String wrapped = isBlock ? ("$$" + singleLine + "$$") : ("$" + singleLine + "$");
                    textBox.setFocused(true);
                    String current = textBox.getText();
                    if (finalStart >= 0 && finalEnd >= finalStart && finalEnd <= current.length()) {
                        textBox.setSelecting(false);
                        textBox.seekCursor(Whence.ABSOLUTE, finalStart);
                        textBox.setSelecting(true);
                        textBox.seekCursor(Whence.ABSOLUTE, finalEnd);
                        textBox.insertText(wrapped);
                        textBox.setSelecting(false);
                    } else {
                        int safePos = Math.max(0, Math.min(savedCursor, current.length()));
                        textBox.setSelecting(false);
                        textBox.seekCursor(Whence.ABSOLUTE, safePos);
                        if (isBlock) {
                            boolean needLeadingNewline = safePos > 0 && current.charAt(safePos - 1) != '\n';
                            boolean needTrailingNewline = safePos < current.length() && current.charAt(safePos) != '\n';
                            wrapped = (needLeadingNewline ? "\n" : "") + wrapped + (needTrailingNewline ? "\n" : "");
                        }
                        textBox.insertText(wrapped);
                    }
                }
        );
        helper.openGui();
    }

    // 在任务查看面板（ViewQuestPanel）编辑模式下右键直接修改某一行描述中的指定公式，并立刻同步到服务端与刷新界面
    public static void openForQuestDescriptionLine(
            ViewQuestPanel viewPanel,
            Quest quest,
            int lineIndex,
            FormulaOccurrence target
    ) {
        BaseScreen parentGui = viewPanel.getGui();
        if (parentGui == null || quest == null || lineIndex < 0) {
            return;
        }
        FormulaEditorScreen helper = new FormulaEditorScreen(
                parentGui,
                target.latex(),
                target.blockMode(),
                (formula, isBlock) -> {
                    List<String> rawLines = new ArrayList<>(quest.getRawDescription());
                    if (lineIndex >= rawLines.size()) {
                        return;
                    }
                    String oldLine = rawLines.get(lineIndex);
                    String singleLine = formula.replace("\r\n", "\n").replace("\n", " ").trim();
                    String wrapped = isBlock ? ("$$" + singleLine + "$$") : ("$" + singleLine + "$");
                    int s = Math.max(0, Math.min(target.start(), oldLine.length()));
                    int e = Math.max(s, Math.min(target.end(), oldLine.length()));
                    String updatedLine = oldLine.substring(0, s) + wrapped + oldLine.substring(e);
                    rawLines.set(lineIndex, updatedLine);
                    quest.getRawDescription().clear();
                    quest.getRawDescription().addAll(rawLines);
                    quest.clearCachedData();
                    MarkdownEditorActions.syncEditedQuest(quest);
                    viewPanel.refreshWidgets();
                }
        );
        helper.openGui();
    }
}
