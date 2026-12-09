package com.quest_markdown.client.markdown;

import com.mojang.blaze3d.systems.RenderSystem;
import com.quest_markdown.client.ClientAssetCache;
import com.quest_markdown.client.gui.FormulaEditorLauncher;
import org.hp.hpslib.media.AnimatedGifCache;
import com.quest_markdown.config.QuestMarkdownClientConfig;
import dev.ftb.mods.ftblibrary.icon.Icon;
import dev.ftb.mods.ftblibrary.icon.Icons;
import dev.ftb.mods.ftblibrary.icon.ItemIcon;
import dev.ftb.mods.ftblibrary.ui.BaseScreen;
import dev.ftb.mods.ftblibrary.ui.ContextMenuItem;
import dev.ftb.mods.ftblibrary.ui.Panel;
import dev.ftb.mods.ftblibrary.ui.TextField;
import dev.ftb.mods.ftblibrary.ui.Theme;
import dev.ftb.mods.ftblibrary.ui.VerticalSpaceWidget;
import dev.ftb.mods.ftblibrary.ui.Widget;
import dev.ftb.mods.ftblibrary.ui.input.MouseButton;
import dev.ftb.mods.ftblibrary.util.TooltipList;
import dev.ftb.mods.ftbquests.client.gui.quests.ViewQuestPanel;
import dev.ftb.mods.ftbquests.quest.Quest;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

// 高质量 Markdown 排版与渲染器：支持平滑 TrueType 字体、行内代码胶囊底框、智能折行、自适应列宽表格与链接交互
public final class MarkdownWidgetRenderer {
    private static final int DEFAULT_TEXT_COLOR = 0xFFE6EDF3;
    private static final int HEADING_TEXT_COLOR = 0xFFF7FAFC;
    private static final int CODE_PILL_BG = 0xCC242933;
    private static final int CODE_PILL_BORDER = 0xAA4A5464;
    private static final int CODE_PILL_TEXT = 0xFFE2E8F0;
    private static final int KEYCAP_BG = 0xDD323946;
    private static final int KEYCAP_BORDER = 0xCC647187;
    private static final int KEYCAP_BOTTOM = 0xEE181D26;
    private static final int KEYCAP_TEXT = 0xFFF1F5F9;
    private static final int LINK_COLOR = 0xFF58A6FF;
    private static final int LINK_HOVER_COLOR = 0xFF8CC5FF;
    private static final int HOVER_LINK_COLOR = 0xFF7DD3FC;
    private static final int HOVER_LINK_HOVER_COLOR = 0xFFBAE6FD;
    private static final int MISSING_LINK_COLOR = 0xFFF87171;
    private static final int MISSING_LINK_HOVER_COLOR = 0xFFFCA5A5;

    private static final float CODE_PILL_PAD_X = 3.0F;
    private static final float CODE_PILL_MARGIN_X = 1.5F;
    private static final float INLINE_ITEM_SIZE = 10.0F;
    private static final float INLINE_ITEM_ADVANCE = 12.0F;
    private static final int BASE_LINE_HEIGHT = 12;

    private MarkdownWidgetRenderer() {
    }

    // 根据 Markdown 文档各块的自然内容宽度估算最舒适的窗口总宽度（包含面板边距），供自动调整 min_width 使用
    public static int estimatePreferredWindowWidth(List<MarkdownBlock> blocks, int minWindowWidth, int maxWindowWidth) {
        int clampedMin = Math.max(200, minWindowWidth);
        int clampedMax = Math.max(clampedMin, maxWindowWidth);
        if (blocks == null || blocks.isEmpty()) {
            return clampedMin;
        }

        float desiredContentWidth = 180.0F;
        MarkdownFontManager.FontSnapshot fontSnap = MarkdownFontManager.snapshot();
        Font monoFont = fontSnap.monoFont();
        Font bodyFont = fontSnap.bodyFont();

        for (MarkdownBlock block : blocks) {
            if (block instanceof MarkdownBlock.Heading heading) {
                float scale = switch (heading.level()) {
                    case 1 -> 1.50F;
                    case 2 -> 1.28F;
                    case 3 -> 1.14F;
                    case 4 -> 1.05F;
                    default -> 1.0F;
                };
                float w = RichTextLayout.measureNaturalWidth(heading.runs(), HEADING_TEXT_COLOR, true) * scale + 8.0F;
                desiredContentWidth = Math.max(desiredContentWidth, w);
            } else if (block instanceof MarkdownBlock.Paragraph paragraph) {
                float w = RichTextLayout.measureNaturalWidth(paragraph.runs(), DEFAULT_TEXT_COLOR, false);
                desiredContentWidth = Math.max(desiredContentWidth, w);
            } else if (block instanceof MarkdownBlock.Blockquote blockquote) {
                if (blockquote.calloutType() != MarkdownBlock.CalloutType.NONE) {
                    String headerText = QuoteWidget.resolveCalloutTitle(blockquote);
                    desiredContentWidth = Math.max(desiredContentWidth, bodyFont.width(headerText) + 22.0F);
                }
                for (List<MarkdownBlock.InlineRun> line : blockquote.lines()) {
                    float w = RichTextLayout.measureNaturalWidth(line, 0xFFB8C4D4, false) + 18.0F;
                    desiredContentWidth = Math.max(desiredContentWidth, w);
                }
            } else if (block instanceof MarkdownBlock.ListItem item) {
                float indent = 16.0F + item.indentLevel() * 12.0F;
                float w = RichTextLayout.measureNaturalWidth(item.runs(), DEFAULT_TEXT_COLOR, false) + indent;
                desiredContentWidth = Math.max(desiredContentWidth, w);
            } else if (block instanceof MarkdownBlock.CodeBlock codeBlock) {
                for (String line : codeBlock.lines()) {
                    float w = monoFont.width(line) + 20.0F;
                    desiredContentWidth = Math.max(desiredContentWidth, w);
                }
            } else if (block instanceof MarkdownBlock.MathBlock mathBlock) {
                RenderedImageCache.RenderedTexture tex = LatexMathRenderer.getBlockFormula(mathBlock.latex());
                if (tex.isReady()) {
                    desiredContentWidth = Math.max(desiredContentWidth, tex.logicalWidth() + 20.0F);
                }
            } else if (block instanceof MarkdownBlock.MermaidBlock mermaidBlock) {
                RenderedImageCache.RenderedTexture tex = MermaidFlowchartRenderer.getOrRender(mermaidBlock.lines());
                if (tex.isReady()) {
                    desiredContentWidth = Math.max(desiredContentWidth, tex.logicalWidth() + 20.0F);
                }
            } else if (block instanceof MarkdownBlock.TableBlock table) {
                int cols = Math.max(1, table.headers().size());
                float[] colMax = new float[cols];
                for (int c = 0; c < cols; c++) {
                    float hw = RichTextLayout.measureNaturalWidth(table.headers().get(c), HEADING_TEXT_COLOR, false) + 16.0F;
                    colMax[c] = Math.max(36.0F, hw);
                }
                for (List<List<MarkdownBlock.InlineRun>> row : table.rows()) {
                    for (int c = 0; c < cols && c < row.size(); c++) {
                        float cw = RichTextLayout.measureNaturalWidth(row.get(c), DEFAULT_TEXT_COLOR, false) + 16.0F;
                        colMax[c] = Math.max(colMax[c], cw);
                    }
                }
                float totalTableW = 4.0F;
                for (float cw : colMax) {
                    totalTableW += cw;
                }
                desiredContentWidth = Math.max(desiredContentWidth, totalTableW);
            } else if (block instanceof MarkdownBlock.ImageBlock imageBlock) {
                float altW = imageBlock.alt().isEmpty() ? 0.0F : bodyFont.width(imageBlock.alt()) + 12.0F;
                float reqW = imageBlock.requestedWidth() != null ? imageBlock.requestedWidth() + 8.0F : 80.0F;
                desiredContentWidth = Math.max(desiredContentWidth, Math.max(reqW, altW));
            } else if (block instanceof MarkdownBlock.FtbNativeBlock ftbBlock) {
                Minecraft mc = Minecraft.getInstance();
                Font vanillaFont = mc != null ? mc.font : bodyFont;
                for (String entry : ftbBlock.entries()) {
                    if (entry == null || entry.isEmpty()) {
                        continue;
                    }
                    Component comp = FtbNativeBlockParser.parseRawEntry(entry, null);
                    float w = vanillaFont.width(comp) + 8.0F;
                    if (comp.getContents() instanceof dev.ftb.mods.ftblibrary.util.client.ImageComponent ic && ic.getWidth() > 0) {
                        w = Math.max(w, ic.getWidth() + 8.0F);
                    }
                    desiredContentWidth = Math.max(desiredContentWidth, w);
                }
            }
        }

        // 加上 ViewQuestPanel 两侧边距与滚动条预留空间，并规整到 10px 倍数
        int rawWindowWidth = Math.round(desiredContentWidth) + 28;
        int rounded = ((rawWindowWidth + 9) / 10) * 10;
        return Math.max(clampedMin, Math.min(clampedMax, rounded));
    }

    public static void appendBlocks(Panel panel, List<MarkdownBlock> blocks, int availableWidth) {
        appendBlocks(panel, blocks, availableWidth, "", null);
    }

    public static void appendBlocks(Panel panel, List<MarkdownBlock> blocks, int availableWidth, String currentDocPath) {
        appendBlocks(panel, blocks, availableWidth, currentDocPath, null);
    }

    public static void appendBlocks(
            Panel panel,
            List<MarkdownBlock> blocks,
            int availableWidth,
            String currentDocPath,
            @Nullable ViewQuestPanel viewQuestPanel
    ) {
        int width = Math.max(60, availableWidth);

        for (int index = 0; index < blocks.size(); index++) {
            MarkdownBlock block = blocks.get(index);
            if (block instanceof MarkdownBlock.Heading heading) {
                if (index > 0) {
                    int topSpace = heading.level() <= 2 ? 9 : 7;
                    panel.add(new VerticalSpaceWidget(panel, topSpace));
                }
                panel.add(new HeadingWidget(panel, heading, width));
                panel.add(new VerticalSpaceWidget(panel, heading.level() <= 2 ? 6 : 4));
            } else if (block instanceof MarkdownBlock.Paragraph paragraph) {
                panel.add(new RichTextWidget(panel, paragraph.runs(), width, 1.0F, DEFAULT_TEXT_COLOR, false, null, null));
                panel.add(new VerticalSpaceWidget(panel, 6));
            } else if (block instanceof MarkdownBlock.Blockquote blockquote) {
                panel.add(new QuoteWidget(panel, blockquote, width));
                panel.add(new VerticalSpaceWidget(panel, 6));
            } else if (block instanceof MarkdownBlock.ListItem item) {
                panel.add(new ListItemWidget(panel, item, width));
                boolean nextIsList = index + 1 < blocks.size() && blocks.get(index + 1) instanceof MarkdownBlock.ListItem;
                panel.add(new VerticalSpaceWidget(panel, nextIsList ? 3 : 6));
            } else if (block instanceof MarkdownBlock.CodeBlock codeBlock) {
                panel.add(new CodeBlockWidget(panel, codeBlock, width));
                panel.add(new VerticalSpaceWidget(panel, 7));
            } else if (block instanceof MarkdownBlock.MathBlock mathBlock) {
                panel.add(new MathBlockWidget(panel, mathBlock.latex(), null, width, null, null));
                panel.add(new VerticalSpaceWidget(panel, 7));
            } else if (block instanceof MarkdownBlock.MermaidBlock mermaidBlock) {
                panel.add(new MermaidWidget(panel, mermaidBlock, width));
                panel.add(new VerticalSpaceWidget(panel, 8));
            } else if (block instanceof MarkdownBlock.HorizontalRule) {
                panel.add(new HorizontalRuleWidget(panel, width, 12, 0x668B949E));
            } else if (block instanceof MarkdownBlock.ImageBlock imageBlock) {
                panel.add(new ImageBlockWidget(panel, imageBlock, currentDocPath, width));
                panel.add(new VerticalSpaceWidget(panel, 6));
            } else if (block instanceof MarkdownBlock.TableBlock tableBlock) {
                panel.add(new TableWidget(panel, tableBlock, width));
                panel.add(new VerticalSpaceWidget(panel, 7));
            } else if (block instanceof MarkdownBlock.FtbNativeBlock ftbBlock) {
                for (String entry : ftbBlock.entries()) {
                    if (entry == null || entry.isEmpty()) {
                        panel.add(new VerticalSpaceWidget(panel, 9));
                    } else if (viewQuestPanel instanceof FtbNativeBlockHost host) {
                        host.quest_markdown$appendNativeFtbEntry(entry, width);
                    } else {
                        TextField fallback = new TextField(panel).setMaxWidth(width).setSpacing(9);
                        fallback.setText(FtbNativeBlockParser.parseRawEntry(entry, null));
                        fallback.setWidth(width);
                        panel.add(fallback);
                    }
                }
                panel.add(new VerticalSpaceWidget(panel, 6));
            }
        }
    }

    // 任务详情页编辑模式下右键直接编辑公式所需的上下文
    public record VanillaMathEditContext(
            ViewQuestPanel viewPanel,
            Quest quest,
            int lineIndex,
            String rawLine,
            boolean canEdit
    ) {
    }

    // 在普通 FTB 原生任务描述行中渲染行内 $...$ 或块级 $$...$$ 数学公式，并支持编辑模式下右键直达公式助手修改
    public static void appendVanillaMath(
            Panel panel,
            VanillaDescriptionMathParser.ParsedVanillaMath parsed,
            TextField originalField,
            int availableWidth,
            @Nullable VanillaMathEditContext editContext
    ) {
        int width = Math.max(60, availableWidth);
        if (parsed instanceof VanillaDescriptionMathParser.BlockMath blockMath) {
            panel.add(new MathBlockWidget(panel, blockMath.latex(), blockMath.color(), width, originalField, editContext));
        } else if (parsed instanceof VanillaDescriptionMathParser.InlineMath inlineMath) {
            panel.add(new RichTextWidget(panel, inlineMath.runs(), width, 1.0F, DEFAULT_TEXT_COLOR, false, originalField, editContext));
        }
    }

    private static boolean openVanillaFormulaContextMenu(
            Widget owner,
            @Nullable VanillaMathEditContext ctx,
            @Nullable TextField editDelegate
    ) {
        if (ctx == null || !ctx.canEdit() || ctx.rawLine() == null) {
            return false;
        }
        BaseScreen gui = owner.getGui();
        if (gui == null) {
            return false;
        }
        List<FormulaStructureParser.FormulaOccurrence> formulas = FormulaStructureParser.findFormulasInText(ctx.rawLine());
        if (formulas.isEmpty()) {
            return false;
        }
        List<ContextMenuItem> items = new ArrayList<>();
        if (formulas.size() == 1) {
            FormulaStructureParser.FormulaOccurrence only = formulas.get(0);
            items.add(new ContextMenuItem(
                    Component.translatable("quest_markdown.formula.edit_this"),
                    Icons.NOTES,
                    b -> FormulaEditorLauncher.openForQuestDescriptionLine(ctx.viewPanel(), ctx.quest(), ctx.lineIndex(), only)
            ));
        } else {
            for (int i = 0; i < formulas.size(); i++) {
                FormulaStructureParser.FormulaOccurrence occ = formulas.get(i);
                String preview = occ.latex().replaceAll("\\s+", " ").trim();
                if (preview.length() > 24) {
                    preview = preview.substring(0, 23) + "…";
                }
                items.add(new ContextMenuItem(
                        Component.translatable("quest_markdown.formula.edit_ith", i + 1, preview),
                        Icons.NOTES,
                        b -> FormulaEditorLauncher.openForQuestDescriptionLine(ctx.viewPanel(), ctx.quest(), ctx.lineIndex(), occ)
                ));
            }
        }
        if (editDelegate != null) {
            items.add(ContextMenuItem.SEPARATOR);
            items.add(new ContextMenuItem(
                    Component.translatable("quest_markdown.formula.edit_native_line"),
                    Icons.SETTINGS,
                    b -> {
                        editDelegate.setPosAndSize(owner.posX, owner.posY, owner.width, owner.height);
                        editDelegate.updateMouseOver(editDelegate.getX() + 1, editDelegate.getY() + 1);
                        editDelegate.mouseDoubleClicked(MouseButton.LEFT);
                    }
            ));
        }
        gui.openContextMenu(items);
        return true;
    }

    // 根据当前字体快照与片段样式解析实际渲染字体与 Minecraft Component（热路径无锁）
    private static StyledPiece resolvePiece(
            MarkdownFontManager.FontSnapshot fontSnap,
            String text,
            MarkdownBlock.InlineRun run,
            int defaultColor,
            boolean isHeading,
            boolean hoveredLink
    ) {
        Font font;
        boolean applyVanillaBold;

        if (run.code()) {
            font = fontSnap.monoFont();
            applyVanillaBold = false;
        } else if (run.bold()) {
            if (fontSnap.smoothActive() && fontSnap.hasDedicatedBold()) {
                // 使用系统独立粗体字形文件，不叠原版位移假粗体
                font = fontSnap.boldFont();
                applyVanillaBold = false;
            } else if (isHeading
                    && fontSnap.mode() == QuestMarkdownClientConfig.FontMode.MINECRAFT_DEFAULT
                    && !fontSnap.modernUiActive()) {
                // 原版 8px 英文位图在放大标题中叠假粗体会发糊，改由字号与亮色体现层级
                font = fontSnap.bodyFont();
                applyVanillaBold = false;
            } else {
                font = fontSnap.bodyFont();
                applyVanillaBold = true;
            }
        } else {
            font = fontSnap.bodyFont();
            applyVanillaBold = false;
        }

        int color;
        if (run.keycap()) {
            color = run.color() != null ? run.color() : KEYCAP_TEXT;
        } else if (run.linkUrl() != null) {
            if (run.color() != null) {
                color = run.color() == MISSING_LINK_COLOR && hoveredLink ? MISSING_LINK_HOVER_COLOR : run.color();
            } else if (QuestLinkHelper.isHoverOnlyLink(run.linkUrl())) {
                color = hoveredLink ? HOVER_LINK_HOVER_COLOR : HOVER_LINK_COLOR;
            } else {
                color = hoveredLink ? LINK_HOVER_COLOR : LINK_COLOR;
            }
        } else if (run.color() != null) {
            color = run.color();
        } else if (run.code()) {
            color = CODE_PILL_TEXT;
        } else {
            color = defaultColor;
        }

        Style style = Style.EMPTY
                .withColor(color)
                .withBold(applyVanillaBold)
                .withItalic(run.italic())
                .withStrikethrough(run.strikethrough())
                .withUnderlined(!run.keycap() && (run.underlined() || run.linkUrl() != null));

        if (!fontSnap.smoothActive()) {
            ResourceLocation vanillaFont = fontSnap.activeVanillaFontId();
            if (!ResourceLocation.withDefaultNamespace("default").equals(vanillaFont)) {
                style = style.withFont(vanillaFont);
            }
        }

        MutableComponent component = Component.literal(text).withStyle(style);
        return new StyledPiece(font, component, color);
    }

    private static StyledPiece resolvePiece(
            String text,
            MarkdownBlock.InlineRun run,
            int defaultColor,
            boolean isHeading,
            boolean hoveredLink
    ) {
        return resolvePiece(MarkdownFontManager.snapshot(), text, run, defaultColor, isHeading, hoveredLink);
    }

    private record StyledPiece(Font font, Component component, int color) {
    }

    private record LinkHit(
            @Nullable String url,
            @Nullable String hoverText,
            @Nullable String itemId
    ) {
    }

    private record LaidOutSegment(
            String text,
            MarkdownBlock.InlineRun run,
            float x,
            float width,
            float textWidth,
            boolean codePill,
            boolean keycapPill,
            @Nullable Icon inlineIcon,
            @Nullable RenderedImageCache.RenderedTexture mathTexture,
            float mathDrawW,
            float mathDrawH
    ) {
    }

    private record LaidOutLine(List<LaidOutSegment> segments, float totalWidth, int height) {
    }

    // 统一行内排版引擎：支持行内代码胶囊、行内 LaTeX 数学公式、智能断词折行与单行自然宽度测算
    private static final class RichTextLayout {
        private final List<LaidOutLine> lines;
        private final int baseLineHeight;
        private final int totalHeight;

        private RichTextLayout(List<LaidOutLine> lines, int baseLineHeight, int defaultColor, boolean isHeading) {
            this.lines = mergeAdjacentTextSegments(lines, defaultColor, isHeading);
            this.baseLineHeight = baseLineHeight;
            int sum = 0;
            for (LaidOutLine line : this.lines) {
                sum += line.height();
            }
            this.totalHeight = Math.max(baseLineHeight, sum);
        }

        // 将同一行中相邻、同属一个 InlineRun 的普通文本合并为连续绘制段，并按完整字符串重算精确渲染宽度以消除逐词取整累计缝隙
        private static List<LaidOutLine> mergeAdjacentTextSegments(List<LaidOutLine> rawLines, int defaultColor, boolean isHeading) {
            MarkdownFontManager.FontSnapshot fontSnap = MarkdownFontManager.snapshot();
            List<LaidOutLine> mergedLines = new ArrayList<>(rawLines.size());
            for (LaidOutLine line : rawLines) {
                List<LaidOutSegment> segs = line.segments();
                if (segs.size() <= 1) {
                    mergedLines.add(line);
                    continue;
                }
                List<LaidOutSegment> compacted = new ArrayList<>(segs.size());
                float cursorX = 0.0F;
                int i = 0;
                while (i < segs.size()) {
                    LaidOutSegment first = segs.get(i);
                    if (first.codePill() || first.keycapPill() || first.inlineIcon() != null || first.mathTexture() != null) {
                        compacted.add(new LaidOutSegment(
                                first.text(),
                                first.run(),
                                cursorX,
                                first.width(),
                                first.textWidth(),
                                first.codePill(),
                                first.keycapPill(),
                                first.inlineIcon(),
                                first.mathTexture(),
                                first.mathDrawW(),
                                first.mathDrawH()
                        ));
                        cursorX += first.width();
                        i++;
                        continue;
                    }
                    StringBuilder sb = new StringBuilder(first.text());
                    int count = 1;
                    float expectedEnd = first.x() + first.width();
                    int j = i + 1;
                    while (j < segs.size()) {
                        LaidOutSegment next = segs.get(j);
                        if (!next.codePill()
                                && !next.keycapPill()
                                && next.inlineIcon() == null
                                && next.mathTexture() == null
                                && next.run() == first.run()
                                && Math.abs(expectedEnd - next.x()) < 0.05F) {
                            sb.append(next.text());
                            expectedEnd = next.x() + next.width();
                            count++;
                            j++;
                        } else {
                            break;
                        }
                    }
                    String mergedText = sb.toString();
                    float segWidth;
                    if (count == 1) {
                        segWidth = first.width();
                    } else {
                        StyledPiece piece = resolvePiece(fontSnap, mergedText, first.run(), defaultColor, isHeading, false);
                        segWidth = piece.font().width(piece.component());
                    }
                    compacted.add(new LaidOutSegment(
                            mergedText,
                            first.run(),
                            cursorX,
                            segWidth,
                            segWidth,
                            false,
                            false,
                            null,
                            null,
                            0.0F,
                            0.0F
                    ));
                    cursorX += segWidth;
                    i = j;
                }
                mergedLines.add(new LaidOutLine(compacted, cursorX, line.height()));
            }
            return mergedLines;
        }

        // 在布局与自然宽测量前一次性解析自动任务/物品标题、动态按键绑定与失效目标着色，避免每帧重复查询
        private static List<MarkdownBlock.InlineRun> resolveDisplayRuns(List<MarkdownBlock.InlineRun> runs) {
            if (runs == null || runs.isEmpty()) {
                return runs;
            }
            boolean needsTransform = false;
            for (MarkdownBlock.InlineRun run : runs) {
                if (run.keybindKey() != null
                        || run.autoLabel()
                        || run.itemId() != null
                        || (run.linkUrl() != null && (run.text().isEmpty() || (run.color() == null && QuestLinkHelper.isMissingTarget(run.linkUrl(), null))))) {
                    needsTransform = true;
                    break;
                }
            }
            if (!needsTransform) {
                return runs;
            }
            List<MarkdownBlock.InlineRun> resolved = new ArrayList<>(runs.size() + 2);
            for (MarkdownBlock.InlineRun run : runs) {
                // 1. 动态按键绑定 {keybind:key.jump}
                if (run.keybindKey() != null) {
                    String keyText = QuestLinkHelper.resolveKeybindText(run.keybindKey());
                    resolved.add(new MarkdownBlock.InlineRun(
                            keyText,
                            run.bold(),
                            run.italic(),
                            run.strikethrough(),
                            false,
                            false,
                            false,
                            run.color(),
                            run.linkUrl(),
                            run.hoverText(),
                            null,
                            false,
                            true,
                            null
                    ));
                    continue;
                }

                // 2. 行内物品（自动标题 [[item:ID]] 或纯图标 ![alt](item:ID)）
                if (run.itemId() != null) {
                    boolean missingItem = QuestLinkHelper.isMissingTarget(run.linkUrl(), run.itemId());
                    if (missingItem) {
                        resolved.add(new MarkdownBlock.InlineRun(
                                "#" + run.itemId(),
                                run.bold(),
                                run.italic(),
                                run.strikethrough(),
                                true,
                                false,
                                false,
                                Integer.valueOf(MISSING_LINK_COLOR),
                                run.linkUrl(),
                                run.hoverText(),
                                null,
                                false,
                                false,
                                null
                        ));
                        continue;
                    }
                    if (run.autoLabel()) {
                        // 拆分为「迷你物品图标」+「自动本地化物品名」两段，自动换行更自然
                        resolved.add(new MarkdownBlock.InlineRun(
                                "",
                                false,
                                false,
                                false,
                                false,
                                false,
                                false,
                                null,
                                run.linkUrl(),
                                run.hoverText(),
                                run.itemId(),
                                false,
                                false,
                                null
                        ));
                        String itemName = QuestLinkHelper.resolveAutoTitle(run.linkUrl(), run.itemId());
                        resolved.add(new MarkdownBlock.InlineRun(
                                itemName,
                                run.bold(),
                                run.italic(),
                                run.strikethrough(),
                                run.underlined(),
                                false,
                                false,
                                run.color(),
                                run.linkUrl(),
                                run.hoverText(),
                                null,
                                false,
                                false,
                                null
                        ));
                        continue;
                    }
                    resolved.add(run);
                    continue;
                }

                // 3. 任务引用自动标题与失效目标红字着色
                if (run.linkUrl() != null) {
                    boolean autoTitle = run.autoLabel() || run.text().isEmpty();
                    boolean missing = run.color() == null && QuestLinkHelper.isMissingTarget(run.linkUrl(), null);
                    if (autoTitle || missing) {
                        String text = autoTitle ? QuestLinkHelper.resolveAutoTitle(run.linkUrl(), null) : run.text();
                        Integer color = missing ? Integer.valueOf(MISSING_LINK_COLOR) : run.color();
                        resolved.add(new MarkdownBlock.InlineRun(
                                text,
                                run.bold(),
                                run.italic(),
                                run.strikethrough(),
                                run.underlined(),
                                run.code(),
                                run.math(),
                                color,
                                run.linkUrl(),
                                run.hoverText(),
                                null,
                                false,
                                run.keycap(),
                                null
                        ));
                        continue;
                    }
                }
                resolved.add(run);
            }
            return resolved;
        }

        static float measureNaturalWidth(List<MarkdownBlock.InlineRun> runs, int defaultColor, boolean isHeading) {
            List<MarkdownBlock.InlineRun> displayRuns = resolveDisplayRuns(runs);
            float maxLine = 0.0F;
            float current = 0.0F;
            for (MarkdownBlock.InlineRun run : displayRuns) {
                if (run.isLineBreak()) {
                    maxLine = Math.max(maxLine, current);
                    current = 0.0F;
                    continue;
                }
                if (run.itemId() != null) {
                    current += INLINE_ITEM_ADVANCE;
                    continue;
                }
                if (run.math()) {
                    RenderedImageCache.RenderedTexture tex = LatexMathRenderer.getInlineFormula(run.text(), run.color());
                    if (tex.isReady()) {
                        current += tex.logicalWidth() + 4.0F;
                        continue;
                    }
                }
                StyledPiece piece = resolvePiece(run.text(), run, defaultColor, isHeading, false);
                float textW = piece.font().width(piece.component());
                if (run.code() || run.keycap()) {
                    current += textW + (CODE_PILL_PAD_X + CODE_PILL_MARGIN_X) * 2.0F;
                } else {
                    current += textW;
                }
            }
            return Math.max(maxLine, current);
        }

        static RichTextLayout layout(
                List<MarkdownBlock.InlineRun> runs,
                float maxWidth,
                int defaultColor,
                boolean isHeading,
                int lineHeight
        ) {
            List<MarkdownBlock.InlineRun> displayRuns = resolveDisplayRuns(runs);
            float limit = Math.max(24.0F, maxWidth);
            List<LaidOutLine> lines = new ArrayList<>();
            List<LaidOutSegment> currentLine = new ArrayList<>();
            float cursorX = 0.0F;
            int currentLineH = lineHeight;

            for (MarkdownBlock.InlineRun run : displayRuns) {
                if (run.isLineBreak()) {
                    lines.add(new LaidOutLine(currentLine, cursorX, currentLineH));
                    currentLine = new ArrayList<>();
                    cursorX = 0.0F;
                    currentLineH = lineHeight;
                    continue;
                }

                // 行内迷你物品图标（10x10 居中对齐当前行高）
                if (run.itemId() != null) {
                    Icon icon = QuestLinkHelper.resolveItemIcon(run.itemId());
                    if (icon != null) {
                        if (cursorX > 0.0F && cursorX + INLINE_ITEM_ADVANCE > limit) {
                            lines.add(new LaidOutLine(currentLine, cursorX, currentLineH));
                            currentLine = new ArrayList<>();
                            cursorX = 0.0F;
                            currentLineH = lineHeight;
                        }
                        currentLine.add(new LaidOutSegment("", run, cursorX, INLINE_ITEM_ADVANCE, INLINE_ITEM_SIZE, false, false, icon, null, 0.0F, 0.0F));
                        cursorX += INLINE_ITEM_ADVANCE;
                        currentLineH = Math.max(currentLineH, 12);
                        continue;
                    }
                }

                // 行内 LaTeX 数学公式贴图（继承颜色，若渲染失败自动回退为行内代码显示）
                if (run.math()) {
                    RenderedImageCache.RenderedTexture tex = LatexMathRenderer.getInlineFormula(run.text(), run.color());
                    if (tex.isReady()) {
                        float drawW = tex.logicalWidth();
                        float drawH = tex.logicalHeight();
                        if (drawW > limit - 4.0F && drawW > 0.0F) {
                            float ratio = (limit - 4.0F) / drawW;
                            drawW *= ratio;
                            drawH *= ratio;
                        }
                        float segW = drawW + 4.0F;
                        if (cursorX > 0.0F && cursorX + segW > limit) {
                            lines.add(new LaidOutLine(currentLine, cursorX, currentLineH));
                            currentLine = new ArrayList<>();
                            cursorX = 0.0F;
                            currentLineH = lineHeight;
                        }
                        currentLine.add(new LaidOutSegment(run.text(), run, cursorX, segW, drawW, false, false, null, tex, drawW, drawH));
                        cursorX += segW;
                        currentLineH = Math.max(currentLineH, (int) Math.ceil(drawH) + 2);
                        continue;
                    }
                }

                if (run.code() || run.keycap() || run.math()) {
                    boolean isKeycap = run.keycap();
                    boolean isCode = !isKeycap;
                    StyledPiece full = resolvePiece(run.text(), run, defaultColor, isHeading, false);
                    float textW = full.font().width(full.component());
                    float pillW = textW + (CODE_PILL_PAD_X + CODE_PILL_MARGIN_X) * 2.0F;
                    if (pillW <= limit) {
                        if (cursorX > 0.0F && cursorX + pillW > limit) {
                            lines.add(new LaidOutLine(currentLine, cursorX, currentLineH));
                            currentLine = new ArrayList<>();
                            cursorX = 0.0F;
                            currentLineH = lineHeight;
                        }
                        currentLine.add(new LaidOutSegment(run.text(), run, cursorX, pillW, textW, isCode, isKeycap, null, null, 0.0F, 0.0F));
                        cursorX += pillW;
                    } else {
                        for (String token : tokenizeForWrap(run.text())) {
                            StyledPiece part = resolvePiece(token, run, defaultColor, isHeading, false);
                            float partTextW = part.font().width(part.component());
                            float partPillW = partTextW + (CODE_PILL_PAD_X + CODE_PILL_MARGIN_X) * 2.0F;
                            if (cursorX > 0.0F && cursorX + partPillW > limit) {
                                lines.add(new LaidOutLine(currentLine, cursorX, currentLineH));
                                currentLine = new ArrayList<>();
                                cursorX = 0.0F;
                                currentLineH = lineHeight;
                            }
                            if (partPillW <= limit) {
                                currentLine.add(new LaidOutSegment(token, run, cursorX, partPillW, partTextW, isCode, isKeycap, null, null, 0.0F, 0.0F));
                                cursorX += partPillW;
                            } else {
                                cursorX = wrapByChars(token, run, isCode, isKeycap, limit, defaultColor, isHeading, lineHeight, lines, currentLine, cursorX);
                                currentLineH = lineHeight;
                            }
                        }
                    }
                    continue;
                }

                for (String token : tokenizeForWrap(run.text())) {
                    StyledPiece piece = resolvePiece(token, run, defaultColor, isHeading, false);
                    float tokenW = piece.font().width(piece.component());
                    if (cursorX > 0.0F && cursorX + tokenW > limit) {
                        if (token.isBlank()) {
                            continue;
                        }
                        lines.add(new LaidOutLine(currentLine, cursorX, currentLineH));
                        currentLine = new ArrayList<>();
                        cursorX = 0.0F;
                        currentLineH = lineHeight;
                    }
                    if (tokenW <= limit || token.length() <= 1) {
                        currentLine.add(new LaidOutSegment(token, run, cursorX, tokenW, tokenW, false, false, null, null, 0.0F, 0.0F));
                        cursorX += tokenW;
                    } else {
                        cursorX = wrapByChars(token, run, false, false, limit, defaultColor, isHeading, lineHeight, lines, currentLine, cursorX);
                        currentLineH = lineHeight;
                    }
                }
            }

            if (!currentLine.isEmpty() || lines.isEmpty()) {
                lines.add(new LaidOutLine(currentLine, cursorX, currentLineH));
            }
            return new RichTextLayout(lines, lineHeight, defaultColor, isHeading);
        }

        private static float wrapByChars(
                String text,
                MarkdownBlock.InlineRun run,
                boolean codePill,
                boolean keycapPill,
                float limit,
                int defaultColor,
                boolean isHeading,
                int lineHeight,
                List<LaidOutLine> lines,
                List<LaidOutSegment> currentLine,
                float cursorX
        ) {
            float extra = (codePill || keycapPill) ? (CODE_PILL_PAD_X + CODE_PILL_MARGIN_X) * 2.0F : 0.0F;
            StringBuilder chunk = new StringBuilder();
            float chunkTextW = 0.0F;

            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                String ch = new String(Character.toChars(cp));
                i += Character.charCount(cp);

                StyledPiece charPiece = resolvePiece(ch, run, defaultColor, isHeading, false);
                float charW = charPiece.font().width(charPiece.component());

                if (cursorX + chunkTextW + charW + extra > limit && (!chunk.isEmpty() || cursorX > 0.0F)) {
                    if (!chunk.isEmpty()) {
                        float segW = chunkTextW + extra;
                        currentLine.add(new LaidOutSegment(chunk.toString(), run, cursorX, segW, chunkTextW, codePill, keycapPill, null, null, 0.0F, 0.0F));
                        cursorX += segW;
                        chunk.setLength(0);
                        chunkTextW = 0.0F;
                    }
                    lines.add(new LaidOutLine(new ArrayList<>(currentLine), cursorX, lineHeight));
                    currentLine.clear();
                    cursorX = 0.0F;
                }
                chunk.append(ch);
                chunkTextW += charW;
            }

            if (!chunk.isEmpty()) {
                float segW = chunkTextW + extra;
                currentLine.add(new LaidOutSegment(chunk.toString(), run, cursorX, segW, chunkTextW, codePill, keycapPill, null, null, 0.0F, 0.0F));
                cursorX += segW;
            }
            return cursorX;
        }

        // 将字符串按中文字、英文词、空白与路径斜杠切分为自然断词单元，避免截断英文单词
        private static List<String> tokenizeForWrap(String text) {
            List<String> tokens = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                int charCount = Character.charCount(cp);
                i += charCount;

                boolean isSpace = Character.isWhitespace(cp);
                boolean isBreakAfter = cp == '/' || cp == '-' || cp == '、' || cp == '，' || cp == '。' || cp == '；' || cp == '：';
                boolean isCjk = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN;

                if (isSpace) {
                    if (!current.isEmpty()) {
                        tokens.add(current.toString());
                        current.setLength(0);
                    }
                    tokens.add(new String(Character.toChars(cp)));
                } else if (isCjk) {
                    if (!current.isEmpty()) {
                        tokens.add(current.toString());
                        current.setLength(0);
                    }
                    tokens.add(new String(Character.toChars(cp)));
                } else if (isBreakAfter) {
                    current.appendCodePoint(cp);
                    tokens.add(current.toString());
                    current.setLength(0);
                } else {
                    current.appendCodePoint(cp);
                }
            }
            if (!current.isEmpty()) {
                tokens.add(current.toString());
            }
            return tokens;
        }

        void draw(
                GuiGraphics graphics,
                float originX,
                float originY,
                float boxWidth,
                float scale,
                MarkdownBlock.Alignment alignment,
                int defaultColor,
                boolean isHeading,
                int mouseX,
                int mouseY
        ) {
            boolean scaled = Math.abs(scale - 1.0F) > 0.001F;
            if (scaled) {
                graphics.pose().pushPose();
                graphics.pose().translate(originX, originY, 0.0F);
                graphics.pose().scale(scale, scale, 1.0F);
            }

            float localMouseX = scaled ? (mouseX - originX) / scale : (mouseX - originX);
            float localMouseY = scaled ? (mouseY - originY) / scale : (mouseY - originY);
            float drawBaseX = scaled ? 0.0F : originX;
            float drawBaseY = scaled ? 0.0F : originY;
            float unscaledBoxW = boxWidth / scale;

            float curLineY = 0.0F;
            MarkdownFontManager.FontSnapshot fontSnap = MarkdownFontManager.snapshot();
            for (LaidOutLine line : lines) {
                int lh = line.height();
                float alignOffset = switch (alignment) {
                    case CENTER -> Math.max(0.0F, (unscaledBoxW - line.totalWidth()) / 2.0F);
                    case RIGHT -> Math.max(0.0F, unscaledBoxW - line.totalWidth());
                    case LEFT -> 0.0F;
                };
                float textCenterOffset = Math.max(0.0F, (lh - baseLineHeight) / 2.0F);

                for (LaidOutSegment seg : line.segments()) {
                    float segLocalX = alignOffset + seg.x();
                    float sx = drawBaseX + segLocalX;

                    if (seg.inlineIcon() != null) {
                        int iconSize = Math.round(INLINE_ITEM_SIZE);
                        int iconX = Math.round(sx + 1.0F);
                        int iconY = Math.round(drawBaseY + curLineY + (lh - iconSize) / 2.0F);
                        seg.inlineIcon().draw(graphics, iconX, iconY, iconSize, iconSize);
                        continue;
                    }

                    if (seg.mathTexture() != null && seg.mathTexture().isReady()) {
                        RenderedImageCache.RenderedTexture tex = seg.mathTexture();
                        int drawW = Math.max(1, Math.round(seg.mathDrawW()));
                        int drawH = Math.max(1, Math.round(seg.mathDrawH()));
                        int drawX = Math.round(sx + 2.0F);
                        int drawY = Math.round(drawBaseY + curLineY + (lh - drawH) / 2.0F);
                        RenderSystem.enableBlend();
                        RenderSystem.defaultBlendFunc();
                        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                        graphics.blit(
                                tex.textureId(),
                                drawX,
                                drawY,
                                drawW,
                                drawH,
                                0.0F,
                                0.0F,
                                tex.pixelWidth(),
                                tex.pixelHeight(),
                                tex.pixelWidth(),
                                tex.pixelHeight()
                        );
                        continue;
                    }

                    boolean hoveredLink = seg.run().linkUrl() != null
                            && localMouseX >= segLocalX && localMouseX <= segLocalX + seg.width()
                            && localMouseY >= curLineY && localMouseY <= curLineY + lh;

                    StyledPiece piece = resolvePiece(fontSnap, seg.text(), seg.run(), defaultColor, isHeading, hoveredLink);
                    float sy = drawBaseY + curLineY + textCenterOffset;

                    if (seg.keycapPill()) {
                        int px1 = Math.round(sx + CODE_PILL_MARGIN_X);
                        int py1 = Math.round(sy - 1.0F);
                        int px2 = Math.round(sx + seg.width() - CODE_PILL_MARGIN_X);
                        int py2 = Math.round(sy + 11.0F);
                        graphics.fill(px1, py1, px2, py2, KEYCAP_BG);
                        graphics.fill(px1, py1, px2, py1 + 1, KEYCAP_BORDER);
                        graphics.fill(px1, py1, px1 + 1, py2, KEYCAP_BORDER);
                        graphics.fill(px2 - 1, py1, px2, py2, KEYCAP_BORDER);
                        graphics.fill(px1, py2 - 2, px2, py2, KEYCAP_BOTTOM);
                        graphics.drawString(
                                piece.font(),
                                piece.component(),
                                Math.round(sx + CODE_PILL_MARGIN_X + CODE_PILL_PAD_X),
                                Math.round(sy + 1.0F),
                                piece.color(),
                                false
                        );
                    } else if (seg.codePill()) {
                        int px1 = Math.round(sx + CODE_PILL_MARGIN_X);
                        int py1 = Math.round(sy - 1.0F);
                        int px2 = Math.round(sx + seg.width() - CODE_PILL_MARGIN_X);
                        int py2 = Math.round(sy + 10.0F);
                        graphics.fill(px1, py1, px2, py2, CODE_PILL_BG);
                        graphics.fill(px1, py1, px2, py1 + 1, CODE_PILL_BORDER);
                        graphics.fill(px1, py2 - 1, px2, py2, CODE_PILL_BORDER);
                        graphics.fill(px1, py1, px1 + 1, py2, CODE_PILL_BORDER);
                        graphics.fill(px2 - 1, py1, px2, py2, CODE_PILL_BORDER);
                        graphics.drawString(
                                piece.font(),
                                piece.component(),
                                Math.round(sx + CODE_PILL_MARGIN_X + CODE_PILL_PAD_X),
                                Math.round(sy + 1.0F),
                                piece.color(),
                                false
                        );
                    } else {
                        graphics.drawString(
                                piece.font(),
                                piece.component(),
                                Math.round(sx),
                                Math.round(sy + 1.0F),
                                piece.color(),
                                false
                        );
                    }
                }
                curLineY += lh;
            }

            if (scaled) {
                graphics.pose().popPose();
            }
        }

        @Nullable
        LinkHit findLinkAt(float originX, float originY, float boxWidth, float scale, MarkdownBlock.Alignment alignment, int mouseX, int mouseY) {
            float localMouseX = (mouseX - originX) / scale;
            float localMouseY = (mouseY - originY) / scale;
            if (localMouseY < 0.0F || localMouseY >= totalHeight) {
                return null;
            }
            LaidOutLine targetLine = null;
            float accY = 0.0F;
            for (LaidOutLine line : lines) {
                if (localMouseY >= accY && localMouseY < accY + line.height()) {
                    targetLine = line;
                    break;
                }
                accY += line.height();
            }
            if (targetLine == null) {
                return null;
            }
            float unscaledBoxW = boxWidth / scale;
            float alignOffset = switch (alignment) {
                case CENTER -> Math.max(0.0F, (unscaledBoxW - targetLine.totalWidth()) / 2.0F);
                case RIGHT -> Math.max(0.0F, unscaledBoxW - targetLine.totalWidth());
                case LEFT -> 0.0F;
            };
            for (LaidOutSegment seg : targetLine.segments()) {
                MarkdownBlock.InlineRun r = seg.run();
                if (r.linkUrl() == null && r.hoverText() == null && r.itemId() == null) {
                    continue;
                }
                float segLocalX = alignOffset + seg.x();
                if (localMouseX >= segLocalX && localMouseX <= segLocalX + seg.width()) {
                    return new LinkHit(r.linkUrl(), r.hoverText(), r.itemId());
                }
            }
            return null;
        }
    }

    private static final class RichTextWidget extends Widget {
        private final RichTextLayout layout;
        private final float scale;
        private final int defaultColor;
        private final boolean isHeading;
        @Nullable
        private final TextField editDelegate;
        @Nullable
        private final VanillaMathEditContext editContext;

        private RichTextWidget(
                Panel panel,
                List<MarkdownBlock.InlineRun> runs,
                int width,
                float scale,
                int defaultColor,
                boolean isHeading,
                @Nullable TextField editDelegate,
                @Nullable VanillaMathEditContext editContext
        ) {
            super(panel);
            this.scale = scale;
            this.defaultColor = defaultColor;
            this.isHeading = isHeading;
            this.editDelegate = editDelegate;
            this.editContext = editContext;
            this.layout = RichTextLayout.layout(runs, width / scale, defaultColor, isHeading, BASE_LINE_HEIGHT);
            setSize(width, Math.max(BASE_LINE_HEIGHT, Math.round(layout.totalHeight * scale)));
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            if (editContext != null && editContext.canEdit() && isMouseOver()) {
                graphics.fill(x - 2, y - 1, x + w + 2, y + h + 1, 0x2258A6FF);
            }
            layout.draw(graphics, x, y, w, scale, MarkdownBlock.Alignment.LEFT, defaultColor, isHeading, getMouseX(), getMouseY());
        }

        @Override
        public void addMouseOverText(TooltipList list) {
            LinkHit hit = layout.findLinkAt(getX(), getY(), width, scale, MarkdownBlock.Alignment.LEFT, getMouseX(), getMouseY());
            if (hit != null) {
                QuestLinkHelper.appendLinkTooltip(hit.url(), hit.hoverText(), hit.itemId(), list);
            }
            if (editContext != null && editContext.canEdit()) {
                list.add(Component.translatable("quest_markdown.formula.right_click_hint").withStyle(ChatFormatting.GRAY));
            }
        }

        @Override
        public boolean mousePressed(MouseButton button) {
            if (button.isLeft() && isMouseOver()) {
                LinkHit hit = layout.findLinkAt(getX(), getY(), width, scale, MarkdownBlock.Alignment.LEFT, getMouseX(), getMouseY());
                if (hit != null && QuestLinkHelper.handleLinkClick(this, hit.url(), hit.itemId())) {
                    return true;
                }
            }
            if (button.isRight() && isMouseOver() && openVanillaFormulaContextMenu(this, editContext, editDelegate)) {
                playClickSound();
                return true;
            }
            if (editDelegate != null && isMouseOver()) {
                editDelegate.setPosAndSize(this.posX, this.posY, this.width, this.height);
                editDelegate.updateMouseOver(getMouseX(), getMouseY());
                return editDelegate.mousePressed(button);
            }
            return super.mousePressed(button);
        }

        @Override
        public boolean mouseDoubleClicked(MouseButton button) {
            if (editDelegate != null && isMouseOver()) {
                editDelegate.setPosAndSize(this.posX, this.posY, this.width, this.height);
                editDelegate.updateMouseOver(getMouseX(), getMouseY());
                return editDelegate.mouseDoubleClicked(button);
            }
            return super.mouseDoubleClicked(button);
        }
    }

    private static final class HeadingWidget extends Widget {
        private final RichTextLayout layout;
        private final float scale;
        private final boolean drawDivider;
        private final int textBlockHeight;

        private HeadingWidget(Panel panel, MarkdownBlock.Heading heading, int width) {
            super(panel);
            boolean smooth = MarkdownFontManager.isSmoothActive() || MarkdownFontManager.isModernUiTextEngineActive();
            this.scale = switch (heading.level()) {
                case 1 -> smooth ? 1.50F : 1.50F;
                case 2 -> smooth ? 1.28F : 1.25F;
                case 3 -> smooth ? 1.14F : 1.12F;
                case 4 -> 1.05F;
                default -> 1.0F;
            };
            this.drawDivider = heading.level() <= 2;
            this.layout = RichTextLayout.layout(heading.runs(), width / scale, HEADING_TEXT_COLOR, true, BASE_LINE_HEIGHT);
            this.textBlockHeight = Math.round(layout.totalHeight * scale);
            int extraDividerHeight = drawDivider ? 6 : 1;
            setSize(width, textBlockHeight + extraDividerHeight);
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            layout.draw(graphics, x, y, w, scale, MarkdownBlock.Alignment.LEFT, HEADING_TEXT_COLOR, true, getMouseX(), getMouseY());
            if (drawDivider) {
                int lineY = y + textBlockHeight + 3;
                graphics.fill(x, lineY, x + w, lineY + 1, 0x558B949E);
            }
        }

        @Override
        public void addMouseOverText(TooltipList list) {
            LinkHit hit = layout.findLinkAt(getX(), getY(), width, scale, MarkdownBlock.Alignment.LEFT, getMouseX(), getMouseY());
            if (hit != null) {
                QuestLinkHelper.appendLinkTooltip(hit.url(), hit.hoverText(), hit.itemId(), list);
            }
        }

        @Override
        public boolean mousePressed(MouseButton button) {
            if (button.isLeft() && isMouseOver()) {
                LinkHit hit = layout.findLinkAt(getX(), getY(), width, scale, MarkdownBlock.Alignment.LEFT, getMouseX(), getMouseY());
                if (hit != null && QuestLinkHelper.handleLinkClick(this, hit.url(), hit.itemId())) {
                    return true;
                }
            }
            return super.mousePressed(button);
        }
    }

    private static final class ListItemWidget extends Widget {
        private static final int INDENT_STEP = 12;
        private static final int MARKER_GAP = 12;

        private final int indentPx;
        private final String marker;
        private final MarkdownBlock.CheckState checkState;
        private final RichTextLayout layout;

        private ListItemWidget(Panel panel, MarkdownBlock.ListItem item, int width) {
            super(panel);
            this.indentPx = 4 + item.indentLevel() * INDENT_STEP;
            this.marker = item.marker();
            this.checkState = item.checkState();
            int markerReserve = checkState != MarkdownBlock.CheckState.NONE ? 14 : MARKER_GAP;
            int contentWidth = Math.max(30, width - indentPx - markerReserve);
            this.layout = RichTextLayout.layout(item.runs(), contentWidth, DEFAULT_TEXT_COLOR, false, BASE_LINE_HEIGHT);
            setSize(width, layout.totalHeight);
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            int markerReserve = checkState != MarkdownBlock.CheckState.NONE ? 14 : MARKER_GAP;
            if (checkState != MarkdownBlock.CheckState.NONE) {
                drawCheckbox(graphics, x + indentPx, y + 1, checkState == MarkdownBlock.CheckState.CHECKED);
            } else {
                Font font = MarkdownFontManager.bodyFont();
                graphics.drawString(font, marker, x + indentPx, y + 1, 0xFF8B9BB4, false);
            }
            layout.draw(
                    graphics,
                    x + indentPx + markerReserve,
                    y,
                    w - indentPx - markerReserve,
                    1.0F,
                    MarkdownBlock.Alignment.LEFT,
                    DEFAULT_TEXT_COLOR,
                    false,
                    getMouseX(),
                    getMouseY()
            );
        }

        private static void drawCheckbox(GuiGraphics graphics, int bx, int by, boolean checked) {
            int size = 9;
            int fill = checked ? 0xFF238636 : 0xCC1E242E;
            int border = checked ? 0xFF3FB950 : 0xFF6E7B8B;
            graphics.fill(bx, by, bx + size, by + size, fill);
            graphics.fill(bx, by, bx + size, by + 1, border);
            graphics.fill(bx, by + size - 1, bx + size, by + size, border);
            graphics.fill(bx, by, bx + 1, by + size, border);
            graphics.fill(bx + size - 1, by, bx + size, by + size, border);
            if (checked) {
                int ck = 0xFFFFFFFF;
                graphics.fill(bx + 2, by + 4, bx + 3, by + 6, ck);
                graphics.fill(bx + 3, by + 5, bx + 4, by + 7, ck);
                graphics.fill(bx + 4, by + 4, bx + 5, by + 6, ck);
                graphics.fill(bx + 5, by + 3, bx + 6, by + 5, ck);
                graphics.fill(bx + 6, by + 2, bx + 7, by + 4, ck);
            }
        }

        @Override
        public void addMouseOverText(TooltipList list) {
            int markerReserve = checkState != MarkdownBlock.CheckState.NONE ? 14 : MARKER_GAP;
            LinkHit hit = layout.findLinkAt(getX() + indentPx + markerReserve, getY(), width - indentPx - markerReserve, 1.0F, MarkdownBlock.Alignment.LEFT, getMouseX(), getMouseY());
            if (hit != null) {
                QuestLinkHelper.appendLinkTooltip(hit.url(), hit.hoverText(), hit.itemId(), list);
            }
        }

        @Override
        public boolean mousePressed(MouseButton button) {
            if (button.isLeft() && isMouseOver()) {
                int markerReserve = checkState != MarkdownBlock.CheckState.NONE ? 14 : MARKER_GAP;
                LinkHit hit = layout.findLinkAt(getX() + indentPx + markerReserve, getY(), width - indentPx - markerReserve, 1.0F, MarkdownBlock.Alignment.LEFT, getMouseX(), getMouseY());
                if (hit != null && QuestLinkHelper.handleLinkClick(this, hit.url(), hit.itemId())) {
                    return true;
                }
            }
            return super.mousePressed(button);
        }
    }

    private static final class HorizontalRuleWidget extends Widget {
        private final int color;

        private HorizontalRuleWidget(Panel panel, int width, int height, int color) {
            super(panel);
            this.color = color;
            setSize(width, height);
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            int lineY = y + h / 2;
            graphics.fill(x, lineY, x + w, lineY + 1, color);
        }
    }

    // 引用块与 GitHub / Obsidian 风格 Callout 提示卡片（> [!NOTE] / [!TIP] / [!IMPORTANT] / [!WARNING] / [!CAUTION]）
    private static final class QuoteWidget extends Widget {
        private static final int PAD_LEFT = 10;
        private static final int PAD_RIGHT = 6;
        private static final int PAD_Y = 6;
        private static final int QUOTE_TEXT_COLOR = 0xFFB8C4D4;
        private static final int CALLOUT_TEXT_COLOR = 0xFFD6E0EC;
        private static final int CALLOUT_HEADER_GAP = 3;

        private final int bgColor;
        private final int barColor;
        private final int textColor;
        @Nullable
        private final RichTextLayout headerLayout;
        private final List<RichTextLayout> lineLayouts = new ArrayList<>();

        private QuoteWidget(Panel panel, MarkdownBlock.Blockquote blockquote, int width) {
            super(panel);
            MarkdownBlock.CalloutType type = blockquote.calloutType();
            this.bgColor = switch (type) {
                case NOTE -> 0x441D3557;
                case TIP -> 0x44143826;
                case IMPORTANT -> 0x442D1B4E;
                case WARNING -> 0x443F2E12;
                case CAUTION -> 0x44451A1A;
                case NONE -> 0x441E2836;
            };
            this.barColor = switch (type) {
                case NOTE -> 0xEE3B82F6;
                case TIP -> 0xEE22C55E;
                case IMPORTANT -> 0xEEA855F7;
                case WARNING -> 0xEEF59E0B;
                case CAUTION -> 0xEEEF4444;
                case NONE -> 0xDD4C9AFF;
            };
            int titleColor = switch (type) {
                case NOTE -> 0xFF60A5FA;
                case TIP -> 0xFF4ADE80;
                case IMPORTANT -> 0xFFC084FC;
                case WARNING -> 0xFFFBBF24;
                case CAUTION -> 0xFFF87171;
                case NONE -> QUOTE_TEXT_COLOR;
            };
            this.textColor = type == MarkdownBlock.CalloutType.NONE ? QUOTE_TEXT_COLOR : CALLOUT_TEXT_COLOR;

            int contentWidth = Math.max(30, width - PAD_LEFT - PAD_RIGHT);
            int totalH = PAD_Y * 2;

            if (type != MarkdownBlock.CalloutType.NONE) {
                String titleText = resolveCalloutTitle(blockquote);
                MarkdownBlock.InlineRun titleRun = new MarkdownBlock.InlineRun(
                        titleText, true, false, false, false, false, false, Integer.valueOf(titleColor), null
                );
                this.headerLayout = RichTextLayout.layout(List.of(titleRun), contentWidth, titleColor, false, BASE_LINE_HEIGHT);
                totalH += headerLayout.totalHeight;
                if (!blockquote.lines().isEmpty()) {
                    totalH += CALLOUT_HEADER_GAP;
                }
            } else {
                this.headerLayout = null;
            }

            for (List<MarkdownBlock.InlineRun> lineRuns : blockquote.lines()) {
                RichTextLayout layout = RichTextLayout.layout(lineRuns, contentWidth, textColor, false, BASE_LINE_HEIGHT);
                lineLayouts.add(layout);
                totalH += layout.totalHeight;
            }
            setSize(width, Math.max(22, totalH));
        }

        private static String resolveCalloutTitle(MarkdownBlock.Blockquote blockquote) {
            if (blockquote.calloutTitle() != null && !blockquote.calloutTitle().isBlank()) {
                return blockquote.calloutTitle();
            }
            String key = switch (blockquote.calloutType()) {
                case NOTE -> "quest_markdown.callout.note";
                case TIP -> "quest_markdown.callout.tip";
                case IMPORTANT -> "quest_markdown.callout.important";
                case WARNING -> "quest_markdown.callout.warning";
                case CAUTION -> "quest_markdown.callout.caution";
                case NONE -> "";
            };
            return key.isEmpty() ? "" : Component.translatable(key).getString();
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            graphics.fill(x, y, x + w, y + h, bgColor);
            graphics.fill(x, y, x + 3, y + h, barColor);
            int curY = y + PAD_Y;
            int contentW = w - PAD_LEFT - PAD_RIGHT;
            if (headerLayout != null) {
                headerLayout.draw(graphics, x + PAD_LEFT, curY, contentW, 1.0F, MarkdownBlock.Alignment.LEFT, textColor, false, getMouseX(), getMouseY());
                curY += headerLayout.totalHeight + (lineLayouts.isEmpty() ? 0 : CALLOUT_HEADER_GAP);
            }
            for (RichTextLayout layout : lineLayouts) {
                layout.draw(graphics, x + PAD_LEFT, curY, contentW, 1.0F, MarkdownBlock.Alignment.LEFT, textColor, false, getMouseX(), getMouseY());
                curY += layout.totalHeight;
            }
        }

        @Nullable
        private LinkHit findLinkAtMouse() {
            int curY = getY() + PAD_Y;
            if (headerLayout != null) {
                curY += headerLayout.totalHeight + (lineLayouts.isEmpty() ? 0 : CALLOUT_HEADER_GAP);
            }
            int contentW = width - PAD_LEFT - PAD_RIGHT;
            for (RichTextLayout layout : lineLayouts) {
                LinkHit hit = layout.findLinkAt(getX() + PAD_LEFT, curY, contentW, 1.0F, MarkdownBlock.Alignment.LEFT, getMouseX(), getMouseY());
                if (hit != null) {
                    return hit;
                }
                curY += layout.totalHeight;
            }
            return null;
        }

        @Override
        public void addMouseOverText(TooltipList list) {
            LinkHit hit = findLinkAtMouse();
            if (hit != null) {
                QuestLinkHelper.appendLinkTooltip(hit.url(), hit.hoverText(), hit.itemId(), list);
            }
        }

        @Override
        public boolean mousePressed(MouseButton button) {
            if (button.isLeft() && isMouseOver()) {
                LinkHit hit = findLinkAtMouse();
                if (hit != null && QuestLinkHelper.handleLinkClick(this, hit.url(), hit.itemId())) {
                    return true;
                }
            }
            return super.mousePressed(button);
        }
    }

    private static final class CodeBlockWidget extends Widget {
        private static final int PAD_X = 8;
        private static final int PAD_Y = 7;
        private static final int CODE_LINE_HEIGHT = 12;

        private final String language;
        private final List<String> wrappedLines = new ArrayList<>();

        private CodeBlockWidget(Panel panel, MarkdownBlock.CodeBlock block, int width) {
            super(panel);
            this.language = block.language();
            Font font = MarkdownFontManager.monoFont();
            int contentWidth = Math.max(30, width - PAD_X * 2);
            for (String raw : block.lines()) {
                if (raw.isEmpty()) {
                    wrappedLines.add("");
                    continue;
                }
                StringBuilder cur = new StringBuilder();
                for (int i = 0; i < raw.length(); ) {
                    int cp = raw.codePointAt(i);
                    String ch = new String(Character.toChars(cp));
                    i += Character.charCount(cp);
                    if (font.width(cur.toString() + ch) > contentWidth && !cur.isEmpty()) {
                        wrappedLines.add(cur.toString());
                        cur.setLength(0);
                    }
                    cur.append(ch);
                }
                if (!cur.isEmpty()) {
                    wrappedLines.add(cur.toString());
                }
            }
            int height = Math.max(24, wrappedLines.size() * CODE_LINE_HEIGHT + PAD_Y * 2);
            setSize(width, height);
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            graphics.fill(x, y, x + w, y + h, 0xCC161B22);
            graphics.fill(x, y, x + w, y + 1, 0x993B434F);
            graphics.fill(x, y + h - 1, x + w, y + h, 0x993B434F);
            graphics.fill(x, y, x + 1, y + h, 0x993B434F);
            graphics.fill(x + w - 1, y, x + w, y + h, 0x993B434F);

            Font font = MarkdownFontManager.monoFont();
            if (!language.isEmpty()) {
                int lw = font.width(language);
                graphics.drawString(font, language, x + w - lw - 6, y + 3, 0x887D8590, false);
            }
            int drawY = y + PAD_Y;
            for (String line : wrappedLines) {
                graphics.drawString(font, line, x + PAD_X, drawY + 1, 0xFFD8DEE9, false);
                drawY += CODE_LINE_HEIGHT;
            }
        }
    }

    // 块级 LaTeX 数学公式控件：高清居中贴图，超宽自动等比缩放，支持继承颜色与编辑模式下右键/双击直达公式助手
    private static final class MathBlockWidget extends Widget {
        private static final int PAD_X = 8;
        private static final int PAD_Y = 6;

        private final RenderedImageCache.RenderedTexture texture;
        private final String fallbackSource;
        private final int drawWidth;
        private final int drawHeight;
        @Nullable
        private final TextField editDelegate;
        @Nullable
        private final VanillaMathEditContext editContext;

        private MathBlockWidget(
                Panel panel,
                String latex,
                @Nullable Integer color,
                int width,
                @Nullable TextField editDelegate,
                @Nullable VanillaMathEditContext editContext
        ) {
            super(panel);
            this.fallbackSource = latex;
            this.editDelegate = editDelegate;
            this.editContext = editContext;
            this.texture = LatexMathRenderer.getBlockFormula(latex, color);
            if (texture.isReady()) {
                float maxDrawW = Math.max(40.0F, width - PAD_X * 2.0F);
                float ratio = texture.logicalWidth() > maxDrawW ? (maxDrawW / texture.logicalWidth()) : 1.0F;
                this.drawWidth = Math.max(1, Math.round(texture.logicalWidth() * ratio));
                this.drawHeight = Math.max(1, Math.round(texture.logicalHeight() * ratio));
                setSize(width, drawHeight + PAD_Y * 2);
            } else {
                this.drawWidth = 0;
                this.drawHeight = 0;
                setSize(width, 28);
            }
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            boolean editableHover = editContext != null && editContext.canEdit() && isMouseOver();
            int border = editableHover ? 0xCC58A6FF : 0x663B434F;
            graphics.fill(x, y, x + w, y + h, editableHover ? 0x881B2534 : 0x66161B22);
            graphics.fill(x, y, x + w, y + 1, border);
            graphics.fill(x, y + h - 1, x + w, y + h, border);
            graphics.fill(x, y, x + 1, y + h, border);
            graphics.fill(x + w - 1, y, x + w, y + h, border);

            if (texture.isReady()) {
                int drawX = x + Math.max(PAD_X, (w - drawWidth) / 2);
                int drawY = y + Math.max(PAD_Y, (h - drawHeight) / 2);
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
                RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                graphics.blit(
                        texture.textureId(),
                        drawX,
                        drawY,
                        drawWidth,
                        drawHeight,
                        0.0F,
                        0.0F,
                        texture.pixelWidth(),
                        texture.pixelHeight(),
                        texture.pixelWidth(),
                        texture.pixelHeight()
                );
            } else {
                Font font = MarkdownFontManager.monoFont();
                graphics.drawString(font, "LaTeX Error: " + texture.errorMessage(), x + PAD_X, y + 4, 0xFFFF7B72, false);
                graphics.drawString(font, fallbackSource, x + PAD_X, y + 16, 0xFFB0BAC5, false);
            }
        }

        @Override
        public void addMouseOverText(TooltipList list) {
            if (editContext != null && editContext.canEdit()) {
                list.add(Component.translatable("quest_markdown.formula.right_click_hint").withStyle(ChatFormatting.GRAY));
            }
        }

        @Override
        public boolean mousePressed(MouseButton button) {
            if (button.isRight() && isMouseOver() && openVanillaFormulaContextMenu(this, editContext, editDelegate)) {
                playClickSound();
                return true;
            }
            if (editDelegate != null && isMouseOver()) {
                editDelegate.setPosAndSize(this.posX, this.posY, this.width, this.height);
                editDelegate.updateMouseOver(getMouseX(), getMouseY());
                return editDelegate.mousePressed(button);
            }
            return super.mousePressed(button);
        }

        @Override
        public boolean mouseDoubleClicked(MouseButton button) {
            if (button.isLeft() && isMouseOver() && editContext != null && editContext.canEdit() && editContext.rawLine() != null) {
                List<FormulaStructureParser.FormulaOccurrence> list = FormulaStructureParser.findFormulasInText(editContext.rawLine());
                if (!list.isEmpty()) {
                    playClickSound();
                    FormulaEditorLauncher.openForQuestDescriptionLine(
                            editContext.viewPanel(),
                            editContext.quest(),
                            editContext.lineIndex(),
                            list.get(0)
                    );
                    return true;
                }
            }
            if (editDelegate != null && isMouseOver()) {
                editDelegate.setPosAndSize(this.posX, this.posY, this.width, this.height);
                editDelegate.updateMouseOver(getMouseX(), getMouseY());
                return editDelegate.mouseDoubleClicked(button);
            }
            return super.mouseDoubleClicked(button);
        }
    }

    // Mermaid 流程图控件：矢量抗锯齿渲染成高清缓存纹理，超宽时等比缩放居中展示
    private static final class MermaidWidget extends Widget {
        private static final int PAD_X = 6;
        private static final int PAD_Y = 6;

        private final RenderedImageCache.RenderedTexture texture;
        private final List<String> fallbackLines;
        private final int drawWidth;
        private final int drawHeight;

        private MermaidWidget(Panel panel, MarkdownBlock.MermaidBlock block, int width) {
            super(panel);
            this.fallbackLines = block.lines();
            this.texture = MermaidFlowchartRenderer.getOrRender(block.lines());
            if (texture.isReady()) {
                float maxDrawW = Math.max(40.0F, width - PAD_X * 2.0F);
                float ratio = texture.logicalWidth() > maxDrawW ? (maxDrawW / texture.logicalWidth()) : 1.0F;
                this.drawWidth = Math.max(1, Math.round(texture.logicalWidth() * ratio));
                this.drawHeight = Math.max(1, Math.round(texture.logicalHeight() * ratio));
                setSize(width, drawHeight + PAD_Y * 2);
            } else {
                this.drawWidth = 0;
                this.drawHeight = 0;
                setSize(width, Math.max(24, fallbackLines.size() * 12 + PAD_Y * 2));
            }
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            graphics.fill(x, y, x + w, y + h, 0x55161B22);
            graphics.fill(x, y, x + w, y + 1, 0x773B434F);
            graphics.fill(x, y + h - 1, x + w, y + h, 0x773B434F);
            graphics.fill(x, y, x + 1, y + h, 0x773B434F);
            graphics.fill(x + w - 1, y, x + w, y + h, 0x773B434F);

            if (texture.isReady()) {
                int drawX = x + Math.max(PAD_X, (w - drawWidth) / 2);
                int drawY = y + Math.max(PAD_Y, (h - drawHeight) / 2);
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
                RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                graphics.blit(
                        texture.textureId(),
                        drawX,
                        drawY,
                        drawWidth,
                        drawHeight,
                        0.0F,
                        0.0F,
                        texture.pixelWidth(),
                        texture.pixelHeight(),
                        texture.pixelWidth(),
                        texture.pixelHeight()
                );
            } else {
                Font font = MarkdownFontManager.monoFont();
                int drawY = y + PAD_Y;
                for (String line : fallbackLines) {
                    graphics.drawString(font, line, x + PAD_X, drawY + 1, 0xFFD8DEE9, false);
                    drawY += 12;
                }
            }
        }
    }

    // 图片与动图控件：支持物品图标、资源包直接路径（含 assets/... 与 GIF）、本地图片/GIF、尺寸缩放（=WxH）、左中右对齐、悬停提示与可点击跳转
    private static final class ImageBlockWidget extends Widget {
        private static final int MAX_IMAGE_HEIGHT = 260;

        @Nullable
        private final Icon fallbackIcon;
        @Nullable
        private final ResourceLocation staticTextureId;
        private final int staticTexW;
        private final int staticTexH;
        @Nullable
        private final AnimatedGifCache.DecodedGif gif;
        @Nullable
        private final String statusText;
        private final String alt;
        private final MarkdownBlock.Alignment alignment;
        @Nullable
        private final String linkUrl;
        @Nullable
        private final String hoverText;
        @Nullable
        private final String itemId;
        private final int drawWidth;
        private final int drawHeight;

        private ImageBlockWidget(Panel panel, MarkdownBlock.ImageBlock block, String currentDocPath, int width) {
            super(panel);
            this.alt = block.alt();
            this.alignment = block.alignment() != null ? block.alignment() : MarkdownBlock.Alignment.CENTER;
            this.linkUrl = block.linkUrl();
            this.hoverText = block.hoverText();
            String src = block.source().trim();
            Integer reqW = block.requestedWidth();
            Integer reqH = block.requestedHeight();

            Icon tmpIcon = null;
            ResourceLocation tmpStaticId = null;
            int tmpStaticW = 0;
            int tmpStaticH = 0;
            AnimatedGifCache.DecodedGif tmpGif = null;
            String tmpStatus = null;
            String tmpItemId = null;
            int tmpDrawW = 0;
            int tmpDrawH = 0;

            if (src.startsWith("item:")) {
                String itemIdStr = src.substring("item:".length()).trim();
                tmpItemId = MarkdownLinkAction.normalizeItemId(itemIdStr);
                ItemStack stack = QuestLinkHelper.resolveItemStack(tmpItemId);
                tmpIcon = !stack.isEmpty() ? ItemIcon.getItemIcon(stack) : Icon.empty();
                int[] sized = applyRequestedSize(24, 24, reqW, reqH, width, MAX_IMAGE_HEIGHT, false);
                tmpDrawW = sized[0];
                tmpDrawH = sized[1];
            } else if (src.startsWith("http://") || src.startsWith("https://")) {
                tmpIcon = Icon.getIcon(src);
                int[] sized = applyRequestedSize(96, 96, reqW, reqH, width, MAX_IMAGE_HEIGHT, false);
                tmpDrawW = sized[0];
                tmpDrawH = sized[1];
            } else {
                ResourceLocation resourceLoc = resolveResourcePackImage(src);
                if (resourceLoc != null) {
                    ResolvedResource resolved = loadResourcePackMedia(resourceLoc);
                    if (resolved.gif() != null && resolved.gif().isReady()) {
                        tmpGif = resolved.gif();
                        int[] fit = applyRequestedSize(tmpGif.width(), tmpGif.height(), reqW, reqH, width, MAX_IMAGE_HEIGHT, true);
                        tmpDrawW = fit[0];
                        tmpDrawH = fit[1];
                    } else if (resolved.staticTex() != null && resolved.staticTex().isReady()) {
                        tmpStaticId = resolved.staticTex().textureId();
                        tmpStaticW = resolved.staticTex().pixelWidth();
                        tmpStaticH = resolved.staticTex().pixelHeight();
                        int[] fit = applyRequestedSize(tmpStaticW, tmpStaticH, reqW, reqH, width, MAX_IMAGE_HEIGHT, true);
                        tmpDrawW = fit[0];
                        tmpDrawH = fit[1];
                    } else {
                        tmpStaticId = resourceLoc;
                        tmpStaticW = 64;
                        tmpStaticH = 64;
                        int[] fit = applyRequestedSize(64, 64, reqW, reqH, width, MAX_IMAGE_HEIGHT, false);
                        tmpDrawW = fit[0];
                        tmpDrawH = fit[1];
                    }
                } else if (!src.contains(":")) {
                    // 配置目录本地图片或 GIF（支持 .drawio.png、../ 相对当前 .md 所在目录或 docs 根目录）
                    String localPath = resolveLocalAssetPath(src);
                    ClientAssetCache.CachedAsset asset = ClientAssetCache.getOrRequest(currentDocPath, localPath);
                    switch (asset.status()) {
                        case READY_GIF -> {
                            tmpGif = asset.gif();
                            int[] fit = applyRequestedSize(tmpGif.width(), tmpGif.height(), reqW, reqH, width, MAX_IMAGE_HEIGHT, true);
                            tmpDrawW = fit[0];
                            tmpDrawH = fit[1];
                        }
                        case READY_STATIC -> {
                            tmpStaticId = asset.staticTexture().textureId();
                            tmpStaticW = asset.staticTexture().pixelWidth();
                            tmpStaticH = asset.staticTexture().pixelHeight();
                            int[] fit = applyRequestedSize(tmpStaticW, tmpStaticH, reqW, reqH, width, MAX_IMAGE_HEIGHT, true);
                            tmpDrawW = fit[0];
                            tmpDrawH = fit[1];
                        }
                        case LOADING -> tmpStatus = "Loading image: " + localPath + "...";
                        case MISSING -> tmpStatus = "Image not found: " + localPath;
                        case ERROR -> tmpStatus = "Image error (" + localPath + "): " + asset.errorMessage();
                    }
                } else {
                    // 回退使用 FTB Icon 解析其它命名空间图标
                    tmpIcon = Icon.getIcon(src);
                    int[] fit = applyRequestedSize(64, 64, reqW, reqH, width, MAX_IMAGE_HEIGHT, false);
                    tmpDrawW = fit[0];
                    tmpDrawH = fit[1];
                }
            }

            this.fallbackIcon = tmpIcon;
            this.staticTextureId = tmpStaticId;
            this.staticTexW = tmpStaticW;
            this.staticTexH = tmpStaticH;
            this.gif = tmpGif;
            this.statusText = tmpStatus;
            this.itemId = tmpItemId;
            this.drawWidth = tmpDrawW;
            this.drawHeight = tmpDrawH;

            int bodyH = statusText != null ? 16 : Math.max(16, drawHeight + 2);
            int totalH = bodyH + (alt.isEmpty() ? 2 : 14);
            setSize(width, totalH);
        }

        private int computeAlignedX(int baseX, int totalW, int elemW) {
            return switch (alignment) {
                case LEFT -> baseX;
                case RIGHT -> baseX + Math.max(0, totalW - elemW);
                case CENTER -> baseX + Math.max(0, (totalW - elemW) / 2);
            };
        }

        private boolean isMouseOverImage() {
            if (drawWidth <= 0 || drawHeight <= 0) {
                return false;
            }
            int drawX = computeAlignedX(getX(), width, drawWidth);
            int drawY = getY() + 1;
            int mx = getMouseX();
            int my = getMouseY();
            return mx >= drawX && mx <= drawX + drawWidth && my >= drawY && my <= drawY + drawHeight;
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            int drawX = computeAlignedX(x, w, drawWidth);
            if (gif != null && gif.isReady()) {
                RenderSystem.enableBlend();
                graphics.blit(
                        gif.currentFrameTexture(),
                        drawX,
                        y + 1,
                        drawWidth,
                        drawHeight,
                        0.0F,
                        0.0F,
                        gif.width(),
                        gif.height(),
                        gif.width(),
                        gif.height()
                );
            } else if (staticTextureId != null) {
                RenderSystem.enableBlend();
                graphics.blit(
                        staticTextureId,
                        drawX,
                        y + 1,
                        drawWidth,
                        drawHeight,
                        0.0F,
                        0.0F,
                        staticTexW,
                        staticTexH,
                        staticTexW,
                        staticTexH
                );
            } else if (fallbackIcon != null && !fallbackIcon.isEmpty()) {
                fallbackIcon.draw(graphics, drawX, y + 1, drawWidth, drawHeight);
            } else if (statusText != null) {
                Font font = MarkdownFontManager.bodyFont();
                graphics.drawString(font, statusText, x + 2, y + 3, 0xFFB0BAC5, false);
            }

            if ((linkUrl != null || itemId != null) && isMouseOverImage()) {
                int bx1 = drawX - 1;
                int by1 = y;
                int bx2 = drawX + drawWidth + 1;
                int by2 = y + drawHeight + 2;
                int border = 0xCC58A6FF;
                graphics.fill(bx1, by1, bx2, by1 + 1, border);
                graphics.fill(bx1, by2 - 1, bx2, by2, border);
                graphics.fill(bx1, by1, bx1 + 1, by2, border);
                graphics.fill(bx2 - 1, by1, bx2, by2, border);
            }

            if (!alt.isEmpty()) {
                Font font = MarkdownFontManager.bodyFont();
                int textW = font.width(alt);
                int textX = computeAlignedX(x, w, textW);
                int altY = y + (statusText != null ? 17 : drawHeight + 4);
                graphics.drawString(font, alt, textX, altY, 0xFFB0BAC5, false);
            }
        }

        @Override
        public void addMouseOverText(TooltipList list) {
            if (!isMouseOverImage()) {
                return;
            }
            if (linkUrl != null || hoverText != null || itemId != null) {
                String effectiveUrl = linkUrl != null ? linkUrl : (itemId != null ? ("item:" + itemId) : null);
                String tooltipItemId = linkUrl != null ? null : itemId;
                QuestLinkHelper.appendLinkTooltip(effectiveUrl, hoverText, tooltipItemId, list);
            }
        }

        @Override
        public boolean mousePressed(MouseButton button) {
            if (button.isLeft() && isMouseOverImage() && (linkUrl != null || itemId != null)) {
                String effectiveUrl = linkUrl != null ? linkUrl : ("item:" + itemId);
                String clickItemId = linkUrl != null ? null : itemId;
                if (QuestLinkHelper.handleLinkClick(this, effectiveUrl, clickItemId)) {
                    return true;
                }
            }
            return super.mousePressed(button);
        }

        private record ResolvedResource(
                @Nullable RenderedImageCache.RenderedTexture staticTex,
                @Nullable AnimatedGifCache.DecodedGif gif
        ) {
        }

        @Nullable
        private static ResourceLocation resolveResourcePackImage(String rawSrc) {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getResourceManager() == null) {
                return null;
            }

            String cleaned = rawSrc.replace('\\', '/');
            while (cleaned.startsWith("/")) {
                cleaned = cleaned.substring(1);
            }

            // 支持直接复制资源包路径 assets/<namespace>/<path>
            if (cleaned.startsWith("assets/")) {
                String rest = cleaned.substring("assets/".length());
                int slash = rest.indexOf('/');
                if (slash > 0 && slash + 1 < rest.length()) {
                    cleaned = rest.substring(0, slash) + ":" + rest.substring(slash + 1);
                }
            }

            if (!cleaned.contains(":")) {
                return null;
            }

            ResourceLocation direct = ResourceLocation.tryParse(cleaned);
            if (direct == null) {
                return null;
            }

            List<ResourceLocation> candidates = new ArrayList<>(6);
            candidates.add(direct);
            String path = direct.getPath();
            String lowerPath = path.toLowerCase(Locale.ROOT);
            boolean hasExt = lowerPath.endsWith(".png") || lowerPath.endsWith(".gif")
                    || lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg");
            if (!hasExt) {
                candidates.add(ResourceLocation.fromNamespaceAndPath(direct.getNamespace(), path + ".png"));
                candidates.add(ResourceLocation.fromNamespaceAndPath(direct.getNamespace(), path + ".gif"));
            }
            if (!path.startsWith("textures/")) {
                candidates.add(ResourceLocation.fromNamespaceAndPath(direct.getNamespace(), "textures/" + path));
                if (!hasExt) {
                    candidates.add(ResourceLocation.fromNamespaceAndPath(direct.getNamespace(), "textures/" + path + ".png"));
                    candidates.add(ResourceLocation.fromNamespaceAndPath(direct.getNamespace(), "textures/" + path + ".gif"));
                }
            }

            for (ResourceLocation candidate : candidates) {
                if (mc.getResourceManager().getResource(candidate).isPresent()) {
                    return candidate;
                }
            }
            return null;
        }

        private static ResolvedResource loadResourcePackMedia(ResourceLocation loc) {
            Minecraft mc = Minecraft.getInstance();
            Optional<Resource> resOpt = mc.getResourceManager().getResource(loc);
            if (resOpt.isEmpty()) {
                return new ResolvedResource(null, null);
            }
            try (InputStream stream = resOpt.get().open()) {
                byte[] bytes = stream.readAllBytes();
                if (AnimatedGifCache.isGifBytes(bytes) || loc.getPath().toLowerCase(Locale.ROOT).endsWith(".gif")) {
                    AnimatedGifCache.DecodedGif decoded = AnimatedGifCache.getOrDecode("qm:res_gif|" + loc, bytes);
                    return new ResolvedResource(null, decoded);
                }
                RenderedImageCache.RenderedTexture tex = RenderedImageCache.getOrCreate("res_img", loc.toString(), () -> {
                    try {
                        BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
                        if (img == null) {
                            return RenderedImageCache.RenderOutput.error("Invalid resource image");
                        }
                        return RenderedImageCache.RenderOutput.ok(img, 1.0F);
                    } catch (Exception e) {
                        return RenderedImageCache.RenderOutput.error(e.getMessage());
                    }
                });
                return new ResolvedResource(tex, null);
            } catch (Exception e) {
                return new ResolvedResource(null, null);
            }
        }

        private static String resolveLocalAssetPath(String rawSrc) {
            String cleaned = rawSrc.replace('\\', '/').trim();
            while (cleaned.startsWith("./")) {
                cleaned = cleaned.substring(2);
            }
            while (cleaned.startsWith("/")) {
                cleaned = cleaned.substring(1);
            }
            return cleaned;
        }

        private static int[] applyRequestedSize(
                int srcW,
                int srcH,
                @Nullable Integer reqW,
                @Nullable Integer reqH,
                int maxW,
                int maxH,
                boolean allowSmallBoost
        ) {
            if (reqW == null && reqH == null) {
                if (allowSmallBoost) {
                    return fitDimensions(srcW, srcH, maxW, maxH);
                }
                float w = Math.max(1, srcW);
                float h = Math.max(1, srcH);
                if (w > maxW) {
                    float r = maxW / w;
                    w *= r;
                    h *= r;
                }
                if (h > maxH) {
                    float r = maxH / h;
                    w *= r;
                    h *= r;
                }
                return new int[]{Math.max(1, Math.round(w)), Math.max(1, Math.round(h))};
            }
            float naturalW = Math.max(1, srcW);
            float naturalH = Math.max(1, srcH);
            float w;
            float h;
            if (reqW != null && reqH != null) {
                w = reqW;
                h = reqH;
            } else if (reqW != null) {
                w = reqW;
                h = naturalH * (w / naturalW);
            } else {
                h = reqH;
                w = naturalW * (h / naturalH);
            }
            if (w > maxW) {
                float r = maxW / w;
                w *= r;
                h *= r;
            }
            if (h > maxH) {
                float r = maxH / h;
                w *= r;
                h *= r;
            }
            return new int[]{Math.max(1, Math.round(w)), Math.max(1, Math.round(h))};
        }

        private static int[] fitDimensions(int srcW, int srcH, int maxW, int maxH) {
            if (srcW <= 0 || srcH <= 0) {
                return new int[]{32, 32};
            }
            float w = srcW;
            float h = srcH;
            // 原版 16x16 等极小贴图适度放大至清晰可读的 32px
            if (Math.max(w, h) <= 24.0F) {
                float boost = 32.0F / Math.max(w, h);
                w *= boost;
                h *= boost;
            }
            if (w > maxW) {
                float r = maxW / w;
                w *= r;
                h *= r;
            }
            if (h > maxH) {
                float r = maxH / h;
                w *= r;
                h *= r;
            }
            return new int[]{Math.max(1, Math.round(w)), Math.max(1, Math.round(h))};
        }
    }

    // 自适应列宽 Markdown 表格：按列内容自然宽度动态分配列宽，避免窄列浪费空间与长文本被挤爆
    private static final class TableWidget extends Widget {
        private static final int CELL_PAD_X = 6;
        private static final int CELL_PAD_Y = 5;

        private final int colCount;
        private final int tableWidth;
        private final int[] colWidths;
        private final List<MarkdownBlock.Alignment> alignments;
        private final List<List<RichTextLayout>> cellLayouts = new ArrayList<>();
        private final int[] rowHeights;

        private TableWidget(Panel panel, MarkdownBlock.TableBlock table, int availableWidth) {
            super(panel);
            this.colCount = Math.max(1, table.headers().size());
            this.alignments = table.alignments();

            List<List<List<MarkdownBlock.InlineRun>>> allRows = new ArrayList<>(1 + table.rows().size());
            allRows.add(table.headers());
            allRows.addAll(table.rows());

            // 1. 测算每列最大自然单行宽度
            float[] naturalWidths = new float[colCount];
            for (int r = 0; r < allRows.size(); r++) {
                List<List<MarkdownBlock.InlineRun>> row = allRows.get(r);
                int defaultCol = r == 0 ? HEADING_TEXT_COLOR : DEFAULT_TEXT_COLOR;
                for (int c = 0; c < colCount; c++) {
                    List<MarkdownBlock.InlineRun> cell = c < row.size() ? row.get(c) : List.of();
                    float w = RichTextLayout.measureNaturalWidth(cell, defaultCol, false) + CELL_PAD_X * 2 + 4;
                    naturalWidths[c] = Math.max(naturalWidths[c], Math.max(32.0F, w));
                }
            }

            // 2. 根据总自然宽度与可用宽度自适应计算每列最终宽度
            this.colWidths = new int[colCount];
            float totalNatural = 0.0F;
            for (float nw : naturalWidths) {
                totalNatural += nw;
            }

            if (totalNatural <= availableWidth) {
                int sum = 0;
                for (int c = 0; c < colCount; c++) {
                    colWidths[c] = Math.round(naturalWidths[c]);
                    sum += colWidths[c];
                }
                // 表格贴近内容宽度，若略小于可用宽则直接采用紧凑宽（更像编辑器预览）
                this.tableWidth = Math.min(availableWidth, sum);
            } else {
                this.tableWidth = availableWidth;
                int[] minW = new int[colCount];
                int minSum = 0;
                float extraNeedSum = 0.0F;
                for (int c = 0; c < colCount; c++) {
                    minW[c] = Math.min(Math.round(naturalWidths[c]), Math.max(36, availableWidth / (colCount + 1)));
                    minSum += minW[c];
                    extraNeedSum += Math.max(0.0F, naturalWidths[c] - minW[c]);
                }
                int remaining = Math.max(0, availableWidth - minSum);
                int assigned = 0;
                for (int c = 0; c < colCount; c++) {
                    float extraNeed = Math.max(0.0F, naturalWidths[c] - minW[c]);
                    int share = extraNeedSum > 0.0F ? Math.round(remaining * (extraNeed / extraNeedSum)) : remaining / colCount;
                    colWidths[c] = minW[c] + share;
                    assigned += colWidths[c];
                }
                if (assigned != availableWidth) {
                    colWidths[colCount - 1] = Math.max(28, colWidths[colCount - 1] + (availableWidth - assigned));
                }
            }

            // 3. 按计算好的列宽排版每个单元格并汇总行高
            this.rowHeights = new int[allRows.size()];
            int totalHeight = 1;
            for (int r = 0; r < allRows.size(); r++) {
                List<List<MarkdownBlock.InlineRun>> row = allRows.get(r);
                int defaultCol = r == 0 ? HEADING_TEXT_COLOR : DEFAULT_TEXT_COLOR;
                List<RichTextLayout> rowLayouts = new ArrayList<>(colCount);
                int maxCellHeight = BASE_LINE_HEIGHT;
                for (int c = 0; c < colCount; c++) {
                    List<MarkdownBlock.InlineRun> cell = c < row.size() ? row.get(c) : List.of();
                    float contentW = Math.max(16.0F, colWidths[c] - CELL_PAD_X * 2);
                    RichTextLayout layout = RichTextLayout.layout(cell, contentW, defaultCol, false, BASE_LINE_HEIGHT);
                    rowLayouts.add(layout);
                    maxCellHeight = Math.max(maxCellHeight, layout.totalHeight);
                }
                cellLayouts.add(rowLayouts);
                rowHeights[r] = maxCellHeight + CELL_PAD_Y * 2;
                totalHeight += rowHeights[r];
            }

            setSize(availableWidth, totalHeight);
        }

        @Override
        public void draw(GuiGraphics graphics, Theme theme, int x, int y, int w, int h) {
            int borderColor = 0x884A5362;
            int curY = y;

            for (int r = 0; r < cellLayouts.size(); r++) {
                int rh = rowHeights[r];
                int bg = r == 0 ? 0xBB232A36 : (r % 2 == 1 ? 0x55161B22 : 0x331E242E);
                graphics.fill(x, curY, x + tableWidth, curY + rh, bg);
                graphics.fill(x, curY, x + tableWidth, curY + 1, borderColor);

                int curX = x;
                List<RichTextLayout> row = cellLayouts.get(r);
                int defaultCol = r == 0 ? HEADING_TEXT_COLOR : DEFAULT_TEXT_COLOR;
                for (int c = 0; c < colCount; c++) {
                    int cw = colWidths[c];
                    graphics.fill(curX, curY, curX + 1, curY + rh, borderColor);
                    RichTextLayout layout = row.get(c);
                    MarkdownBlock.Alignment align = c < alignments.size() ? alignments.get(c) : MarkdownBlock.Alignment.LEFT;
                    int cellY = curY + Math.max(CELL_PAD_Y, (rh - layout.totalHeight) / 2);
                    layout.draw(
                            graphics,
                            curX + CELL_PAD_X,
                            cellY,
                            cw - CELL_PAD_X * 2,
                            1.0F,
                            align,
                            defaultCol,
                            false,
                            getMouseX(),
                            getMouseY()
                    );
                    curX += cw;
                }
                graphics.fill(x + tableWidth - 1, curY, x + tableWidth, curY + rh, borderColor);
                curY += rh;
            }
            graphics.fill(x, curY, x + tableWidth, curY + 1, borderColor);
        }

        @Nullable
        private LinkHit findLinkAtMouse() {
            int mx = getMouseX();
            int my = getMouseY();
            int curY = getY();
            for (int r = 0; r < cellLayouts.size(); r++) {
                int rh = rowHeights[r];
                if (my >= curY && my < curY + rh) {
                    int curX = getX();
                    List<RichTextLayout> row = cellLayouts.get(r);
                    for (int c = 0; c < colCount; c++) {
                        int cw = colWidths[c];
                        if (mx >= curX && mx < curX + cw) {
                            RichTextLayout layout = row.get(c);
                            MarkdownBlock.Alignment align = c < alignments.size() ? alignments.get(c) : MarkdownBlock.Alignment.LEFT;
                            int cellY = curY + Math.max(CELL_PAD_Y, (rh - layout.totalHeight) / 2);
                            return layout.findLinkAt(curX + CELL_PAD_X, cellY, cw - CELL_PAD_X * 2, 1.0F, align, mx, my);
                        }
                        curX += cw;
                    }
                    return null;
                }
                curY += rh;
            }
            return null;
        }

        @Override
        public void addMouseOverText(TooltipList list) {
            LinkHit hit = findLinkAtMouse();
            if (hit != null) {
                QuestLinkHelper.appendLinkTooltip(hit.url(), hit.hoverText(), hit.itemId(), list);
            }
        }

        @Override
        public boolean mousePressed(MouseButton button) {
            if (button.isLeft() && isMouseOver()) {
                LinkHit hit = findLinkAtMouse();
                if (hit != null && QuestLinkHelper.handleLinkClick(this, hit.url(), hit.itemId())) {
                    return true;
                }
            }
            return super.mousePressed(button);
        }
    }
}
