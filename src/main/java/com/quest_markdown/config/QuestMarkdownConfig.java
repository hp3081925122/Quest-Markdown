package com.quest_markdown.config;

import net.minecraftforge.common.ForgeConfigSpec;

// 模组通用配置，控制外部 Markdown 文档目录、多语言回退、大小上限与原生描述公式支持
public final class QuestMarkdownConfig {
    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.ConfigValue<String> DOCS_DIRECTORY;
    public static final ForgeConfigSpec.BooleanValue AUTO_CREATE_DOCS_DIRECTORY;
    public static final ForgeConfigSpec.BooleanValue ENABLE_LANGUAGE_FALLBACK;
    public static final ForgeConfigSpec.IntValue MAX_DOCUMENT_BYTES;
    public static final ForgeConfigSpec.IntValue MAX_ASSET_BYTES;
    public static final ForgeConfigSpec.BooleanValue ENABLE_MATH_IN_VANILLA_DESCRIPTIONS;

    public static final ForgeConfigSpec.BooleanValue ENABLE_AUTO_WINDOW_WIDTH;
    public static final ForgeConfigSpec.IntValue AUTO_WINDOW_MIN_WIDTH;
    public static final ForgeConfigSpec.IntValue AUTO_WINDOW_MAX_WIDTH;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
        builder.push("documents");

        DOCS_DIRECTORY = builder
                .comment(
                        "外部 Markdown 文档根目录。支持相对游戏目录的路径（例如 config/quest_markdown/docs）或绝对路径。",
                        "服务端会从此目录读取 .md 文档并同步给客户端。"
                )
                .define("docsDirectory", "config/quest_markdown/docs");

        AUTO_CREATE_DOCS_DIRECTORY = builder
                .comment("首次启动时若文档目录不存在，是否自动创建目录并生成示例文档 example.md。")
                .define("autoCreateDocsDirectory", true);

        ENABLE_LANGUAGE_FALLBACK = builder
                .comment("是否按客户端语言优先查找 <docsDirectory>/<lang>/<path>，找不到时依次回退 en_us 与根目录。")
                .define("enableLanguageFallback", true);

        MAX_DOCUMENT_BYTES = builder
                .comment("单个 Markdown 文档允许读取与同步的最大字节数，避免超大文件影响联机同步。")
                .defineInRange("maxDocumentBytes", 262144, 1024, 4194304);

        MAX_ASSET_BYTES = builder
                .comment("文档目录内单个本地图片/GIF（含 .drawio.png）允许读取与同步的最大字节数（默认 4 MB）。")
                .defineInRange("maxAssetBytes", 4194304, 16384, 16777216);

        ENABLE_MATH_IN_VANILLA_DESCRIPTIONS = builder
                .comment("是否允许在未使用外部 .md 的普通 FTB 任务描述行中直接使用 $...$ 与 $$...$$ LaTeX 数学公式。")
                .define("enableMathInVanillaDescriptions", true);

        builder.pop();
        builder.push("autoWindowWidth");

        ENABLE_AUTO_WINDOW_WIDTH = builder
                .comment(
                        "是否根据引用的 Markdown 文档内容自动设置任务的“最小任务窗口宽度（min_width）”。",
                        "同一文档路径仅自动应用一次，避免覆盖作者后续手动调整；当引用的 .md 路径变更时会重新自动计算一次。"
                )
                .define("enableAutoWindowWidth", true);

        AUTO_WINDOW_MIN_WIDTH = builder
                .comment("自动计算任务窗口宽度的下限（像素）。")
                .defineInRange("autoWindowMinWidth", 240, 200, 1200);

        AUTO_WINDOW_MAX_WIDTH = builder
                .comment("自动计算任务窗口宽度的上限（像素），避免超长文档把任务弹窗拉得过宽。")
                .defineInRange("autoWindowMaxWidth", 460, 240, 1200);

        builder.pop();
        SPEC = builder.build();
    }

    private QuestMarkdownConfig() {
    }
}
