package com.quest_markdown.client.markdown;

import com.quest_markdown.QuestMarkdown;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.CubicCurve2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 纯 Java 轻量 Mermaid 流程图解析与 Java2D 抗锯齿矢量渲染器，支持 flowchart / graph 与 subgraph
public final class MermaidFlowchartRenderer {
    private static final float SUPERSAMPLE = 2.0F;

    private static final Pattern HEADER_PATTERN = Pattern.compile("^(?:flowchart|graph)\\s+(TD|TB|BT|LR|RL)\\b.*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUBGRAPH_PATTERN = Pattern.compile("^subgraph\\s+(?:([A-Za-z0-9_\\-]+)\\s*\\[([^\\]]+)\\]|\"([^\"]+)\"|(.+))$", Pattern.CASE_INSENSITIVE);
    // 匹配连线运算符及其前后内联标签：-->|label|、-- label -->、-. label .->、== label ==>、-.->、==>、-->、---
    private static final Pattern EDGE_TOKEN_PATTERN = Pattern.compile(
            "(?:--\\s+([^\\n\\r-]+?)\\s+-->)"
                    + "|(?:-\\.\\s+([^\\n\\r.]+?)\\s+\\.->)"
                    + "|(?:==\\s+([^\\n\\r=]+?)\\s+==>)"
                    + "|((?:-->|-.->|==>|---|\\.-\\.-))\\s*(?:\\|([^|]+)\\|)?"
    );

    private static final Color NODE_BG_TOP = new Color(0x28, 0x33, 0x45, 245);
    private static final Color NODE_BG_BOTTOM = new Color(0x1E, 0x26, 0x34, 245);
    private static final Color NODE_BORDER = new Color(0x58, 0xA6, 0xFF, 220);

    private static final Color DIAMOND_BG_TOP = new Color(0x36, 0x2C, 0x47, 245);
    private static final Color DIAMOND_BG_BOTTOM = new Color(0x26, 0x20, 0x34, 245);
    private static final Color DIAMOND_BORDER = new Color(0xB3, 0x88, 0xFF, 230);

    private static final Color STADIUM_BG_TOP = new Color(0x1F, 0x3A, 0x34, 245);
    private static final Color STADIUM_BG_BOTTOM = new Color(0x18, 0x2C, 0x28, 245);
    private static final Color STADIUM_BORDER = new Color(0x3F, 0xB9, 0x80, 230);

    private static final Color SUBGRAPH_BG = new Color(0x1B, 0x24, 0x33, 125);
    private static final Color SUBGRAPH_BORDER = new Color(0x6E, 0x85, 0xA3, 180);
    private static final Color SUBGRAPH_TITLE = new Color(0xA6, 0xC8, 0xFF, 235);

    private static final Color EDGE_COLOR = new Color(0x94, 0xA3, 0xB8, 235);
    private static final Color EDGE_THICK_COLOR = new Color(0x58, 0xA6, 0xFF, 245);
    private static final Color LABEL_BG = new Color(0x16, 0x1B, 0x22, 235);
    private static final Color LABEL_BORDER = new Color(0x47, 0x55, 0x69, 200);
    private static final Color TEXT_COLOR = new Color(0xED, 0xF2, 0xF7);

    private static volatile Font cachedNodeFont;
    private static volatile Font cachedLabelFont;
    private static volatile Font cachedTitleFont;
    private static final Object FONT_INIT_LOCK = new Object();

    private MermaidFlowchartRenderer() {
    }

    // 后台预热 Java2D 系统字体映射表，避免首次遇到 Mermaid 流程图时阻塞渲染主线程
    public static void warmup() {
        if (cachedNodeFont != null) {
            return;
        }
        long startNs = System.nanoTime();
        ensureFonts();
        // 触发一次轻量 FontMetrics 测量，确保系统字体度量管线热身完成
        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D pg = probe.createGraphics();
        try {
            FontMetrics fm = pg.getFontMetrics(cachedNodeFont);
            fm.stringWidth("A中");
        } finally {
            pg.dispose();
        }
        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0D;
        QuestMarkdown.LOGGER.info(
                "Warmed up Mermaid AWT font ({}) in {} ms",
                cachedNodeFont != null ? cachedNodeFont.getFamily() : "unknown",
                String.format(Locale.ROOT, "%.2f", elapsedMs)
        );
    }

    // 后台线程预渲染 Mermaid 流程图并存入待上传缓冲池
    public static void preRender(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return;
        }
        String source = String.join("\n", lines);
        if (RenderedImageCache.hasCachedOrPreRendered("mermaid", source)) {
            return;
        }
        RenderedImageCache.RenderOutput out = renderFlowchart(lines);
        RenderedImageCache.putPreRendered("mermaid", source, out);
    }

    public static boolean isSupportedFlowchart(List<String> lines) {
        if (lines == null) {
            return false;
        }
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("%%")) {
                continue;
            }
            return HEADER_PATTERN.matcher(trimmed).matches();
        }
        return false;
    }

    public static RenderedImageCache.RenderedTexture getOrRender(List<String> lines) {
        String source = String.join("\n", lines);
        return RenderedImageCache.getOrCreate("mermaid", source, () -> renderFlowchart(lines));
    }

    private enum Direction {
        TD, BT, LR, RL
    }

    private enum NodeShape {
        RECT, ROUND, STADIUM, DIAMOND, CIRCLE
    }

    private enum EdgeStyle {
        SOLID_ARROW, DOTTED_ARROW, THICK_ARROW, SOLID_LINE, DOTTED_LINE
    }

    private static final class FlowNode {
        final String id;
        String label;
        NodeShape shape = NodeShape.RECT;
        int layer = 0;
        float x;
        float y;
        float width;
        float height;
        List<String> wrappedLines = List.of();

        FlowNode(String id, String label) {
            this.id = id;
            this.label = label;
        }
    }

    private static final class FlowEdge {
        final String from;
        final String to;
        final EdgeStyle style;
        final String label;
        boolean backEdge;

        FlowEdge(String from, String to, EdgeStyle style, String label) {
            this.from = from;
            this.to = to;
            this.style = style;
            this.label = label == null ? "" : label.trim();
        }
    }

    private static final class Subgraph {
        final String title;
        final Set<String> nodeIds = new HashSet<>();

        Subgraph(String title) {
            this.title = title;
        }
    }

    private static final class ParsedGraph {
        Direction direction = Direction.TD;
        final Map<String, FlowNode> nodes = new LinkedHashMap<>();
        final List<FlowEdge> edges = new ArrayList<>();
        final List<Subgraph> subgraphs = new ArrayList<>();

        FlowNode getOrCreate(String id) {
            return nodes.computeIfAbsent(id, key -> new FlowNode(key, key));
        }
    }

    private static RenderedImageCache.RenderOutput renderFlowchart(List<String> rawLines) {
        ParsedGraph graph = parse(rawLines);
        if (graph == null || graph.nodes.isEmpty()) {
            return RenderedImageCache.RenderOutput.error("Unsupported or empty Mermaid flowchart");
        }

        ensureFonts();

        // 1. 测量每个节点尺寸
        BufferedImage probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D pg = probe.createGraphics();
        pg.setFont(cachedNodeFont);
        FontMetrics nodeFm = pg.getFontMetrics(cachedNodeFont);
        FontMetrics labelFm = pg.getFontMetrics(cachedLabelFont);
        FontMetrics titleFm = pg.getFontMetrics(cachedTitleFont);

        for (FlowNode node : graph.nodes.values()) {
            String normalized = node.label.replace("<br/>", "\n").replace("<br>", "\n").replace("\\n", "\n");
            String[] split = normalized.split("\n", -1);
            List<String> lines = new ArrayList<>();
            int maxLineW = 0;
            for (String s : split) {
                String t = s.trim();
                lines.add(t);
                maxLineW = Math.max(maxLineW, nodeFm.stringWidth(t));
            }
            node.wrappedLines = lines;
            int textH = Math.max(1, lines.size()) * nodeFm.getHeight();
            if (node.shape == NodeShape.DIAMOND) {
                node.width = Math.max(76.0F, maxLineW * 1.45F + 32.0F);
                node.height = Math.max(48.0F, textH * 1.65F + 22.0F);
            } else if (node.shape == NodeShape.CIRCLE) {
                float diameter = Math.max(46.0F, Math.max(maxLineW, textH) + 22.0F);
                node.width = diameter;
                node.height = diameter;
            } else {
                node.width = Math.max(66.0F, maxLineW + 28.0F);
                node.height = Math.max(32.0F, textH + 16.0F);
            }
        }
        pg.dispose();

        // 2. 回边检测 + 分层拓扑布局
        layoutGraph(graph);

        boolean horizontal = graph.direction == Direction.LR || graph.direction == Direction.RL;
        boolean reversed = graph.direction == Direction.BT || graph.direction == Direction.RL;

        int maxLayer = 0;
        for (FlowNode node : graph.nodes.values()) {
            maxLayer = Math.max(maxLayer, node.layer);
        }
        if (reversed) {
            for (FlowNode node : graph.nodes.values()) {
                node.layer = maxLayer - node.layer;
            }
        }

        List<List<FlowNode>> layers = new ArrayList<>(maxLayer + 1);
        for (int l = 0; l <= maxLayer; l++) {
            layers.add(new ArrayList<>());
        }
        for (FlowNode node : graph.nodes.values()) {
            layers.get(node.layer).add(node);
        }

        // 重心排序减少边交叉；同时将同一子图内的节点聚合在一起，避免子图包围盒误框外部节点
        Map<String, Integer> nodeSubgraphIndex = new HashMap<>();
        for (int sgIdx = 0; sgIdx < graph.subgraphs.size(); sgIdx++) {
            for (String nodeId : graph.subgraphs.get(sgIdx).nodeIds) {
                nodeSubgraphIndex.putIfAbsent(nodeId, sgIdx);
            }
        }
        Map<String, List<String>> parents = new HashMap<>();
        for (FlowEdge edge : graph.edges) {
            if (!edge.backEdge) {
                parents.computeIfAbsent(edge.to, k -> new ArrayList<>()).add(edge.from);
            }
        }
        Map<String, Integer> orderInLayer = new HashMap<>();
        for (int i = 0; i < layers.get(0).size(); i++) {
            orderInLayer.put(layers.get(0).get(i).id, i);
        }
        for (int l = 1; l <= maxLayer; l++) {
            List<FlowNode> cur = layers.get(l);
            cur.sort(Comparator
                    .comparingInt((FlowNode n) -> nodeSubgraphIndex.getOrDefault(n.id, Integer.MAX_VALUE))
                    .thenComparingDouble(node -> {
                        List<String> ps = parents.get(node.id);
                        if (ps == null || ps.isEmpty()) {
                            return 9999.0;
                        }
                        double sum = 0.0;
                        int cnt = 0;
                        for (String p : ps) {
                            Integer idx = orderInLayer.get(p);
                            if (idx != null) {
                                sum += idx;
                                cnt++;
                            }
                        }
                        return cnt == 0 ? 9999.0 : sum / cnt;
                    }));
            for (int i = 0; i < cur.size(); i++) {
                orderInLayer.put(cur.get(i).id, i);
            }
        }

        // 3. 计算每层尺寸与精确坐标
        float layerGap = horizontal ? 56.0F : 46.0F;
        float nodeGap = horizontal ? 26.0F : 30.0F;
        float outerPadX = 28.0F;
        float outerPadY = graph.subgraphs.isEmpty() ? 24.0F : 38.0F;

        float[] layerThickness = new float[maxLayer + 1];
        float[] layerSpan = new float[maxLayer + 1];
        float maxSpan = 0.0F;
        for (int l = 0; l <= maxLayer; l++) {
            List<FlowNode> list = layers.get(l);
            float thick = 0.0F;
            float span = 0.0F;
            for (int i = 0; i < list.size(); i++) {
                FlowNode n = list.get(i);
                thick = Math.max(thick, horizontal ? n.width : n.height);
                span += horizontal ? n.height : n.width;
                if (i > 0) {
                    span += nodeGap;
                }
            }
            layerThickness[l] = thick;
            layerSpan[l] = span;
            maxSpan = Math.max(maxSpan, span);
        }

        boolean hasBackEdges = graph.edges.stream().anyMatch(e -> e.backEdge);
        float backEdgeMargin = hasBackEdges ? 34.0F : 0.0F;

        float cursorMain = horizontal ? outerPadX : outerPadY;
        for (int l = 0; l <= maxLayer; l++) {
            List<FlowNode> list = layers.get(l);
            float startCross = (horizontal ? outerPadY : outerPadX) + (maxSpan - layerSpan[l]) / 2.0F;
            float cursorCross = startCross;
            for (FlowNode n : list) {
                if (horizontal) {
                    n.x = cursorMain + (layerThickness[l] - n.width) / 2.0F;
                    n.y = cursorCross;
                    cursorCross += n.height + nodeGap;
                } else {
                    n.x = cursorCross;
                    n.y = cursorMain + (layerThickness[l] - n.height) / 2.0F;
                    cursorCross += n.width + nodeGap;
                }
            }
            cursorMain += layerThickness[l] + layerGap;
        }

        float totalMain = cursorMain - layerGap + (horizontal ? outerPadX : outerPadY);
        float totalCross = maxSpan + (horizontal ? outerPadY * 2.0F : outerPadX * 2.0F) + backEdgeMargin;

        // 若存在子图，给与子图包围盒相交的外部节点施加最小推开偏移，避免视觉上被误框入子图
        for (Subgraph sg : graph.subgraphs) {
            float sgMinX = Float.MAX_VALUE;
            float sgMinY = Float.MAX_VALUE;
            float sgMaxX = -Float.MAX_VALUE;
            float sgMaxY = -Float.MAX_VALUE;
            for (String id : sg.nodeIds) {
                FlowNode n = graph.nodes.get(id);
                if (n != null) {
                    sgMinX = Math.min(sgMinX, n.x - 14.0F);
                    sgMinY = Math.min(sgMinY, n.y - 24.0F);
                    sgMaxX = Math.max(sgMaxX, n.x + n.width + 14.0F);
                    sgMaxY = Math.max(sgMaxY, n.y + n.height + 12.0F);
                }
            }
            if (sgMinX >= sgMaxX) {
                continue;
            }
            for (FlowNode n : graph.nodes.values()) {
                if (sg.nodeIds.contains(n.id)) {
                    continue;
                }
                boolean overlapX = n.x < sgMaxX && (n.x + n.width) > sgMinX;
                boolean overlapY = n.y < sgMaxY && (n.y + n.height) > sgMinY;
                if (overlapX && overlapY) {
                    if (horizontal) {
                        n.y = sgMaxY + 14.0F;
                    } else {
                        n.x = sgMaxX + 14.0F;
                    }
                }
            }
        }

        // 重新按所有节点与子图的实际边界计算画布总尺寸
        float maxRight = 0.0F;
        float maxBottom = 0.0F;
        for (FlowNode n : graph.nodes.values()) {
            maxRight = Math.max(maxRight, n.x + n.width + outerPadX);
            maxBottom = Math.max(maxBottom, n.y + n.height + outerPadY);
        }
        float canvasW = Math.max(horizontal ? totalMain : totalCross, maxRight + (horizontal ? 0.0F : backEdgeMargin));
        float canvasH = Math.max(horizontal ? totalCross : totalMain, maxBottom + (horizontal ? backEdgeMargin : 0.0F));

        int pixelW = Math.min(4096, Math.max(64, Math.round(canvasW * SUPERSAMPLE)));
        int pixelH = Math.min(4096, Math.max(64, Math.round(canvasH * SUPERSAMPLE)));

        // 4. 高清抗锯齿离屏绘制
        BufferedImage image = new BufferedImage(pixelW, pixelH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.scale(SUPERSAMPLE, SUPERSAMPLE);

            // 4a. 绘制子图分组框
            for (Subgraph sg : graph.subgraphs) {
                drawSubgraph(g, graph, sg, titleFm);
            }

            // 4b. 绘制所有连线与标签
            for (FlowEdge edge : graph.edges) {
                FlowNode from = graph.nodes.get(edge.from);
                FlowNode to = graph.nodes.get(edge.to);
                if (from != null && to != null) {
                    drawEdge(g, from, to, edge, horizontal, canvasW, canvasH, labelFm);
                }
            }

            // 4c. 绘制所有节点卡片
            for (FlowNode node : graph.nodes.values()) {
                drawNode(g, node, nodeFm);
            }
        } finally {
            g.dispose();
        }

        return RenderedImageCache.RenderOutput.ok(image, SUPERSAMPLE);
    }

    private static void drawSubgraph(Graphics2D g, ParsedGraph graph, Subgraph sg, FontMetrics titleFm) {
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        int count = 0;
        for (String id : sg.nodeIds) {
            FlowNode n = graph.nodes.get(id);
            if (n == null) {
                continue;
            }
            minX = Math.min(minX, n.x);
            minY = Math.min(minY, n.y);
            maxX = Math.max(maxX, n.x + n.width);
            maxY = Math.max(maxY, n.y + n.height);
            count++;
        }
        if (count == 0) {
            return;
        }
        float padX = 14.0F;
        float padTop = 24.0F;
        float padBottom = 12.0F;
        RoundRectangle2D box = new RoundRectangle2D.Float(
                minX - padX,
                minY - padTop,
                (maxX - minX) + padX * 2.0F,
                (maxY - minY) + padTop + padBottom,
                10.0F,
                10.0F
        );
        g.setColor(SUBGRAPH_BG);
        g.fill(box);

        Stroke oldStroke = g.getStroke();
        g.setColor(SUBGRAPH_BORDER);
        g.setStroke(new BasicStroke(1.2F, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10.0F, new float[]{5.0F, 4.0F}, 0.0F));
        g.draw(box);
        g.setStroke(oldStroke);

        g.setFont(cachedTitleFont);
        g.setColor(SUBGRAPH_TITLE);
        g.drawString(sg.title, minX - padX + 8.0F, minY - padTop + titleFm.getAscent() + 5.0F);
    }

    private static void drawEdge(
            Graphics2D g,
            FlowNode from,
            FlowNode to,
            FlowEdge edge,
            boolean horizontal,
            float canvasW,
            float canvasH,
            FontMetrics labelFm
    ) {
        float x1;
        float y1;
        float x2;
        float y2;
        float cx1;
        float cy1;
        float cx2;
        float cy2;
        float labelX;
        float labelY;

        if (edge.backEdge) {
            // 回边沿外侧弧线优雅绕行
            if (horizontal) {
                x1 = from.x + from.width / 2.0F;
                y1 = from.y + from.height;
                x2 = to.x + to.width / 2.0F;
                y2 = to.y + to.height;
                float detourY = Math.min(canvasH - 14.0F, Math.max(y1, y2) + 36.0F);
                cx1 = x1;
                cy1 = detourY;
                cx2 = x2;
                cy2 = detourY;
                labelX = (x1 + x2) / 2.0F;
                labelY = detourY - 4.0F;
            } else {
                x1 = from.x + from.width;
                y1 = from.y + from.height / 2.0F;
                x2 = to.x + to.width;
                y2 = to.y + to.height / 2.0F;
                float detourX = Math.min(canvasW - 14.0F, Math.max(x1, x2) + 38.0F);
                cx1 = detourX;
                cy1 = y1;
                cx2 = detourX;
                cy2 = y2;
                labelX = detourX - 4.0F;
                labelY = (y1 + y2) / 2.0F;
            }
        } else if (horizontal) {
            boolean forward = to.x >= from.x;
            x1 = forward ? (from.x + from.width) : from.x;
            y1 = from.y + from.height / 2.0F;
            x2 = forward ? to.x : (to.x + to.width);
            y2 = to.y + to.height / 2.0F;
            float midX = (x1 + x2) / 2.0F;
            cx1 = midX;
            cy1 = y1;
            cx2 = midX;
            cy2 = y2;
            labelX = midX;
            labelY = (y1 + y2) / 2.0F;
        } else {
            boolean downward = to.y >= from.y;
            x1 = from.x + from.width / 2.0F;
            y1 = downward ? (from.y + from.height) : from.y;
            x2 = to.x + to.width / 2.0F;
            y2 = downward ? to.y : (to.y + to.height);
            float midY = (y1 + y2) / 2.0F;
            cx1 = x1;
            cy1 = midY;
            cx2 = x2;
            cy2 = midY;
            labelX = (x1 + x2) / 2.0F;
            labelY = midY;
        }

        Stroke oldStroke = g.getStroke();
        Color lineColor = edge.style == EdgeStyle.THICK_ARROW ? EDGE_THICK_COLOR : EDGE_COLOR;
        g.setColor(lineColor);
        if (edge.style == EdgeStyle.DOTTED_ARROW || edge.style == EdgeStyle.DOTTED_LINE) {
            g.setStroke(new BasicStroke(1.5F, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10.0F, new float[]{4.5F, 4.0F}, 0.0F));
        } else if (edge.style == EdgeStyle.THICK_ARROW) {
            g.setStroke(new BasicStroke(2.6F, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        } else {
            g.setStroke(new BasicStroke(1.6F, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        }

        g.draw(new CubicCurve2D.Float(x1, y1, cx1, cy1, cx2, cy2, x2, y2));
        g.setStroke(oldStroke);

        boolean hasArrow = edge.style == EdgeStyle.SOLID_ARROW
                || edge.style == EdgeStyle.DOTTED_ARROW
                || edge.style == EdgeStyle.THICK_ARROW;
        if (hasArrow) {
            double angle = Math.atan2(y2 - cy2, x2 - cx2);
            if (Math.hypot(x2 - cx2, y2 - cy2) < 1.0) {
                angle = Math.atan2(y2 - y1, x2 - x1);
            }
            drawArrowHead(g, x2, y2, angle, lineColor);
        }

        if (!edge.label.isEmpty()) {
            int lw = labelFm.stringWidth(edge.label);
            int lh = labelFm.getHeight();
            float bx = labelX - lw / 2.0F - 5.0F;
            float by = labelY - lh / 2.0F - 2.0F;
            RoundRectangle2D pill = new RoundRectangle2D.Float(bx, by, lw + 10.0F, lh + 4.0F, 6.0F, 6.0F);
            g.setColor(LABEL_BG);
            g.fill(pill);
            g.setColor(LABEL_BORDER);
            g.setStroke(new BasicStroke(1.0F));
            g.draw(pill);
            g.setFont(cachedLabelFont);
            g.setColor(TEXT_COLOR);
            g.drawString(edge.label, bx + 5.0F, by + labelFm.getAscent() + 2.0F);
        }
    }

    private static void drawArrowHead(Graphics2D g, float tipX, float tipY, double angle, Color color) {
        double arrowLen = 8.0;
        double arrowSpread = Math.toRadians(27.0);
        int x1 = Math.round((float) (tipX - arrowLen * Math.cos(angle - arrowSpread)));
        int y1 = Math.round((float) (tipY - arrowLen * Math.sin(angle - arrowSpread)));
        int x2 = Math.round((float) (tipX - arrowLen * Math.cos(angle + arrowSpread)));
        int y2 = Math.round((float) (tipY - arrowLen * Math.sin(angle + arrowSpread)));
        Polygon head = new Polygon(
                new int[]{Math.round(tipX), x1, x2},
                new int[]{Math.round(tipY), y1, y2},
                3
        );
        g.setColor(color);
        g.fill(head);
    }

    private static void drawNode(Graphics2D g, FlowNode node, FontMetrics fm) {
        Color topColor;
        Color bottomColor;
        Color borderColor;
        if (node.shape == NodeShape.DIAMOND) {
            topColor = DIAMOND_BG_TOP;
            bottomColor = DIAMOND_BG_BOTTOM;
            borderColor = DIAMOND_BORDER;
        } else if (node.shape == NodeShape.STADIUM || node.shape == NodeShape.CIRCLE) {
            topColor = STADIUM_BG_TOP;
            bottomColor = STADIUM_BG_BOTTOM;
            borderColor = STADIUM_BORDER;
        } else {
            topColor = NODE_BG_TOP;
            bottomColor = NODE_BG_BOTTOM;
            borderColor = NODE_BORDER;
        }

        GradientPaint gradient = new GradientPaint(node.x, node.y, topColor, node.x, node.y + node.height, bottomColor);
        g.setPaint(gradient);
        Stroke oldStroke = g.getStroke();
        g.setStroke(new BasicStroke(1.6F));

        if (node.shape == NodeShape.DIAMOND) {
            int cx = Math.round(node.x + node.width / 2.0F);
            int cy = Math.round(node.y + node.height / 2.0F);
            Polygon diamond = new Polygon(
                    new int[]{cx, Math.round(node.x + node.width), cx, Math.round(node.x)},
                    new int[]{Math.round(node.y), cy, Math.round(node.y + node.height), cy},
                    4
            );
            g.fill(diamond);
            g.setColor(borderColor);
            g.draw(diamond);
        } else if (node.shape == NodeShape.CIRCLE) {
            Ellipse2D circle = new Ellipse2D.Float(node.x, node.y, node.width, node.height);
            g.fill(circle);
            g.setColor(borderColor);
            g.draw(circle);
        } else {
            float arc = switch (node.shape) {
                case STADIUM -> node.height;
                case ROUND -> 14.0F;
                default -> 7.0F;
            };
            RoundRectangle2D rect = new RoundRectangle2D.Float(node.x, node.y, node.width, node.height, arc, arc);
            g.fill(rect);
            g.setColor(borderColor);
            g.draw(rect);
        }
        g.setStroke(oldStroke);

        // 居中绘制节点文本
        g.setFont(cachedNodeFont);
        g.setColor(TEXT_COLOR);
        int totalTextH = node.wrappedLines.size() * fm.getHeight();
        float startY = node.y + (node.height - totalTextH) / 2.0F + fm.getAscent();
        for (int i = 0; i < node.wrappedLines.size(); i++) {
            String line = node.wrappedLines.get(i);
            int lw = fm.stringWidth(line);
            float tx = node.x + (node.width - lw) / 2.0F;
            g.drawString(line, tx, startY + i * fm.getHeight());
        }
    }

    private static void layoutGraph(ParsedGraph graph) {
        Map<String, List<FlowEdge>> outgoing = new HashMap<>();
        for (String id : graph.nodes.keySet()) {
            outgoing.put(id, new ArrayList<>());
        }
        for (FlowEdge edge : graph.edges) {
            outgoing.computeIfAbsent(edge.from, k -> new ArrayList<>()).add(edge);
        }

        // DFS 标记回边，防止存在环路时布局死循环
        Set<String> visited = new HashSet<>();
        Set<String> onStack = new HashSet<>();
        for (String id : graph.nodes.keySet()) {
            if (!visited.contains(id)) {
                markBackEdgesDfs(id, outgoing, visited, onStack);
            }
        }

        // 基于 Kahn 拓扑序的最长路径分层
        Map<String, Integer> inDegree = new HashMap<>();
        for (String id : graph.nodes.keySet()) {
            inDegree.put(id, 0);
        }
        for (FlowEdge edge : graph.edges) {
            if (!edge.backEdge) {
                inDegree.merge(edge.to, 1, Integer::sum);
            }
        }

        Queue<String> queue = new ArrayDeque<>();
        for (String id : graph.nodes.keySet()) {
            if (inDegree.getOrDefault(id, 0) == 0) {
                queue.add(id);
            }
        }

        while (!queue.isEmpty()) {
            String u = queue.poll();
            FlowNode uNode = graph.nodes.get(u);
            for (FlowEdge edge : outgoing.getOrDefault(u, List.of())) {
                if (edge.backEdge) {
                    continue;
                }
                FlowNode vNode = graph.nodes.get(edge.to);
                if (vNode != null) {
                    vNode.layer = Math.max(vNode.layer, uNode.layer + 1);
                }
                int rem = inDegree.merge(edge.to, -1, Integer::sum);
                if (rem == 0) {
                    queue.add(edge.to);
                }
            }
        }
    }

    private static void markBackEdgesDfs(
            String u,
            Map<String, List<FlowEdge>> outgoing,
            Set<String> visited,
            Set<String> onStack
    ) {
        visited.add(u);
        onStack.add(u);
        for (FlowEdge edge : outgoing.getOrDefault(u, List.of())) {
            if (edge.from.equals(edge.to) || onStack.contains(edge.to)) {
                edge.backEdge = true;
            } else if (!visited.contains(edge.to)) {
                markBackEdgesDfs(edge.to, outgoing, visited, onStack);
            }
        }
        onStack.remove(u);
    }

    private static ParsedGraph parse(List<String> rawLines) {
        ParsedGraph graph = null;
        List<Subgraph> activeSubgraphs = new ArrayList<>();

        for (String rawLine : rawLines) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("%%")) {
                continue;
            }

            if (graph == null) {
                Matcher header = HEADER_PATTERN.matcher(trimmed);
                if (!header.matches()) {
                    return null;
                }
                graph = new ParsedGraph();
                String dir = header.group(1).toUpperCase(Locale.ROOT);
                graph.direction = switch (dir) {
                    case "BT" -> Direction.BT;
                    case "LR" -> Direction.LR;
                    case "RL" -> Direction.RL;
                    default -> Direction.TD;
                };
                continue;
            }

            // 跳过暂不支持的样式声明行
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.startsWith("classdef ") || lower.startsWith("class ") || lower.startsWith("style ")
                    || lower.startsWith("linkstyle ") || lower.startsWith("click ") || lower.startsWith("direction ")) {
                continue;
            }

            // 子图开始与结束
            Matcher sgMatcher = SUBGRAPH_PATTERN.matcher(trimmed);
            if (sgMatcher.matches()) {
                String title = sgMatcher.group(2) != null ? sgMatcher.group(2)
                        : sgMatcher.group(3) != null ? sgMatcher.group(3)
                        : sgMatcher.group(4);
                Subgraph sg = new Subgraph(title == null ? "Group" : title.trim());
                graph.subgraphs.add(sg);
                activeSubgraphs.add(sg);
                continue;
            }
            if ("end".equalsIgnoreCase(trimmed)) {
                if (!activeSubgraphs.isEmpty()) {
                    activeSubgraphs.remove(activeSubgraphs.size() - 1);
                }
                continue;
            }

            // 按分号拆成多条语句
            for (String statement : trimmed.split(";")) {
                String stmt = statement.trim();
                if (!stmt.isEmpty()) {
                    parseStatement(graph, stmt, activeSubgraphs);
                }
            }
        }

        return graph;
    }

    private static void parseStatement(ParsedGraph graph, String stmt, List<Subgraph> activeSubgraphs) {
        Matcher matcher = EDGE_TOKEN_PATTERN.matcher(stmt);
        List<String> nodeGroups = new ArrayList<>();
        List<EdgeStyle> edgeStyles = new ArrayList<>();
        List<String> edgeLabels = new ArrayList<>();

        int lastEnd = 0;
        while (matcher.find()) {
            nodeGroups.add(stmt.substring(lastEnd, matcher.start()).trim());
            if (matcher.group(1) != null) {
                edgeStyles.add(EdgeStyle.SOLID_ARROW);
                edgeLabels.add(matcher.group(1).trim());
            } else if (matcher.group(2) != null) {
                edgeStyles.add(EdgeStyle.DOTTED_ARROW);
                edgeLabels.add(matcher.group(2).trim());
            } else if (matcher.group(3) != null) {
                edgeStyles.add(EdgeStyle.THICK_ARROW);
                edgeLabels.add(matcher.group(3).trim());
            } else {
                String op = matcher.group(4);
                EdgeStyle style = switch (op) {
                    case "-.->" -> EdgeStyle.DOTTED_ARROW;
                    case "==>" -> EdgeStyle.THICK_ARROW;
                    case "---" -> EdgeStyle.SOLID_LINE;
                    case ".-.-" -> EdgeStyle.DOTTED_LINE;
                    default -> EdgeStyle.SOLID_ARROW;
                };
                edgeStyles.add(style);
                edgeLabels.add(matcher.group(5) != null ? matcher.group(5).trim() : "");
            }
            lastEnd = matcher.end();
        }
        nodeGroups.add(stmt.substring(lastEnd).trim());

        if (edgeStyles.isEmpty()) {
            parseNodeGroup(graph, nodeGroups.get(0), activeSubgraphs);
            return;
        }

        List<List<FlowNode>> resolvedGroups = new ArrayList<>(nodeGroups.size());
        for (String groupExpr : nodeGroups) {
            resolvedGroups.add(parseNodeGroup(graph, groupExpr, activeSubgraphs));
        }

        for (int i = 0; i < edgeStyles.size(); i++) {
            List<FlowNode> sources = resolvedGroups.get(i);
            List<FlowNode> targets = resolvedGroups.get(i + 1);
            for (FlowNode src : sources) {
                for (FlowNode dst : targets) {
                    graph.edges.add(new FlowEdge(src.id, dst.id, edgeStyles.get(i), edgeLabels.get(i)));
                }
            }
        }
    }

    private static List<FlowNode> parseNodeGroup(ParsedGraph graph, String groupExpr, List<Subgraph> activeSubgraphs) {
        List<FlowNode> result = new ArrayList<>();
        if (groupExpr.isEmpty()) {
            return result;
        }
        for (String part : groupExpr.split("&")) {
            FlowNode node = parseSingleNode(graph, part.trim());
            if (node != null) {
                result.add(node);
                for (Subgraph sg : activeSubgraphs) {
                    sg.nodeIds.add(node.id);
                }
            }
        }
        return result;
    }

    private static FlowNode parseSingleNode(ParsedGraph graph, String expr) {
        if (expr.isEmpty()) {
            return null;
        }
        int shapeStart = -1;
        for (int i = 0; i < expr.length(); i++) {
            char c = expr.charAt(i);
            if (c == '[' || c == '(' || c == '{') {
                shapeStart = i;
                break;
            }
        }
        if (shapeStart < 0) {
            String id = expr.replaceAll("\\s+", "_");
            return graph.getOrCreate(id);
        }

        String id = expr.substring(0, shapeStart).trim();
        if (id.isEmpty()) {
            return null;
        }
        String shapePart = expr.substring(shapeStart).trim();
        FlowNode node = graph.getOrCreate(id);

        if (shapePart.startsWith("([") && shapePart.endsWith("])")) {
            node.shape = NodeShape.STADIUM;
            node.label = unquote(shapePart.substring(2, shapePart.length() - 2));
        } else if (shapePart.startsWith("((") && shapePart.endsWith("))")) {
            node.shape = NodeShape.CIRCLE;
            node.label = unquote(shapePart.substring(2, shapePart.length() - 2));
        } else if (shapePart.startsWith("[") && shapePart.endsWith("]")) {
            node.shape = NodeShape.RECT;
            node.label = unquote(shapePart.substring(1, shapePart.length() - 1));
        } else if (shapePart.startsWith("(") && shapePart.endsWith(")")) {
            node.shape = NodeShape.ROUND;
            node.label = unquote(shapePart.substring(1, shapePart.length() - 1));
        } else if (shapePart.startsWith("{") && shapePart.endsWith("}")) {
            node.shape = NodeShape.DIAMOND;
            node.label = unquote(shapePart.substring(1, shapePart.length() - 1));
        }
        return node;
    }

    private static String unquote(String text) {
        String s = text.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static void ensureFonts() {
        if (cachedNodeFont != null) {
            return;
        }
        synchronized (FONT_INIT_LOCK) {
            if (cachedNodeFont != null) {
                return;
            }
            String[] preferredNames = {"Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC", "Noto Sans CJK SC", "SansSerif"};
            String chosen = Font.SANS_SERIF;
            for (String name : preferredNames) {
                Font probe = new Font(name, Font.PLAIN, 12);
                if (probe.getFamily().equalsIgnoreCase(name) || probe.canDisplay('中')) {
                    chosen = name;
                    break;
                }
            }
            cachedLabelFont = new Font(chosen, Font.PLAIN, 10);
            cachedTitleFont = new Font(chosen, Font.BOLD, 11);
            cachedNodeFont = new Font(chosen, Font.PLAIN, 12);
        }
    }
}
