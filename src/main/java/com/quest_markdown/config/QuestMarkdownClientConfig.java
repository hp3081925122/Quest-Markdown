package com.quest_markdown.config;

import net.minecraftforge.common.ForgeConfigSpec;

// 客户端渲染配置，支持在平滑系统 TrueType 字体、Uniform 字体与原版像素字体间自由切换
public final class QuestMarkdownClientConfig {
    public enum FontMode {
        SMOOTH_SYSTEM,
        MINECRAFT_UNIFORM,
        MINECRAFT_DEFAULT
    }

    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.EnumValue<FontMode> FONT_MODE;
    public static final ForgeConfigSpec.ConfigValue<String> CUSTOM_FONT_PATH;
    public static final ForgeConfigSpec.ConfigValue<String> CUSTOM_BOLD_FONT_PATH;
    public static final ForgeConfigSpec.ConfigValue<String> CUSTOM_MONO_FONT_PATH;
    public static final ForgeConfigSpec.DoubleValue SMOOTH_FONT_SIZE;
    public static final ForgeConfigSpec.DoubleValue SMOOTH_FONT_OVERSAMPLE;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
        builder.push("rendering");

        FONT_MODE = builder
                .comment(
                        "Markdown 文档渲染字体模式：",
                        "SMOOTH_SYSTEM - 自动加载本机高清 TrueType 字体（如微软雅黑 + Consolas），缩放清晰无锯齿；",
                        "MINECRAFT_UNIFORM - 使用原版统一高清点阵字体（minecraft:uniform），中英粗细一致；",
                        "MINECRAFT_DEFAULT - 使用原版默认像素字体。"
                )
                .defineEnum("fontMode", FontMode.SMOOTH_SYSTEM);

        CUSTOM_FONT_PATH = builder
                .comment("可选：手动指定正文字体文件（.ttf / .ttc / .otf），支持绝对路径或相对游戏目录路径，留空自动探测系统字体。")
                .define("customFontPath", "");

        CUSTOM_BOLD_FONT_PATH = builder
                .comment("可选：手动指定粗体/标题字体文件，留空自动探测系统粗体字体（例如微软雅黑 Bold）。")
                .define("customBoldFontPath", "");

        CUSTOM_MONO_FONT_PATH = builder
                .comment("可选：手动指定代码等宽字体文件，留空自动探测系统等宽字体（例如 Consolas）。")
                .define("customMonoFontPath", "");

        SMOOTH_FONT_SIZE = builder
                .comment("平滑 TrueType 字体的基准渲染字号（像素）。")
                .defineInRange("smoothFontSize", 10.5D, 7.0D, 18.0D);

        SMOOTH_FONT_OVERSAMPLE = builder
                .comment("平滑 TrueType 字体的超采样倍率，越高越锐利，推荐 4.0。")
                .defineInRange("smoothFontOversample", 4.0D, 2.0D, 6.0D);

        builder.pop();
        SPEC = builder.build();
    }

    private QuestMarkdownClientConfig() {
    }
}
