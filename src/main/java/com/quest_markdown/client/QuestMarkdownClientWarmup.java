package com.quest_markdown.client;

import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.markdown.LatexMathRenderer;
import com.quest_markdown.client.markdown.MarkdownFontManager;
import com.quest_markdown.client.markdown.MermaidFlowchartRenderer;
import com.quest_markdown.config.QuestMarkdownClientConfig;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.event.config.ModConfigEvent;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

// 客户端后台预热与异步任务调度器（1.20.1 Forge）：提前预读系统字体、初始化 JLaTeXMath 与 Mermaid AWT 字体，并承载文档与图片后台解码
public final class QuestMarkdownClientWarmup {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "quest-markdown-worker");
        thread.setDaemon(true);
        thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 1));
        return thread;
    });

    private static final AtomicBoolean ENGINE_WARMUP_SCHEDULED = new AtomicBoolean(false);
    private static final AtomicBoolean FONT_WARMUP_SCHEDULED = new AtomicBoolean(false);

    private QuestMarkdownClientWarmup() {
    }

    // 统一在客户端初始化阶段注册所有仅客户端事件，避免服务端加载客户端事件类签名
    public static void registerClientListeners(IEventBus modEventBus) {
        modEventBus.addListener(QuestMarkdownEditorMenu::clientSetup);
        modEventBus.addListener(QuestMarkdownClientWarmup::onClientConfigLoading);
        modEventBus.addListener(QuestMarkdownClientWarmup::onClientConfigReloading);
        MinecraftForge.EVENT_BUS.addListener(QuestMarkdownClientWarmup::onClientLoggingIn);
        MinecraftForge.EVENT_BUS.addListener(QuestMarkdownClientWarmup::onClientLoggingOut);
    }

    public static void runAsync(Runnable task) {
        WORKER.execute(() -> {
            try {
                task.run();
            } catch (Throwable throwable) {
                QuestMarkdown.LOGGER.warn("Quest Markdown async worker task failed: {}", throwable.getMessage(), throwable);
            }
        });
    }

    // 在客户端初始化阶段异步预热与配置无关的重型引擎（JLaTeXMath 与 Mermaid AWT 字体）
    public static void scheduleStartupWarmup() {
        if (ENGINE_WARMUP_SCHEDULED.compareAndSet(false, true)) {
            runAsync(() -> {
                long totalStart = System.nanoTime();
                if (QuestMarkdownClientConfig.SPEC.isLoaded() && FONT_WARMUP_SCHEDULED.compareAndSet(false, true)) {
                    tryTriggerFontPreload("startup");
                }
                LatexMathRenderer.warmup();
                MermaidFlowchartRenderer.warmup();
                double totalMs = (System.nanoTime() - totalStart) / 1_000_000.0D;
                QuestMarkdown.LOGGER.info(
                        "Quest Markdown background engine warmup finished in {} ms",
                        String.format(Locale.ROOT, "%.2f", totalMs)
                );
            });
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            mc.execute(() -> scheduleFontPreloadIfReady("client-setup-idle"));
        }
    }

    public static void onClientConfigLoading(ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() != QuestMarkdownClientConfig.SPEC) {
            return;
        }
        scheduleFontPreloadIfReady("config-loading");
    }

    public static void onClientConfigReloading(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() != QuestMarkdownClientConfig.SPEC) {
            return;
        }
        QuestMarkdown.LOGGER.info("Quest Markdown client config reloaded; invalidating smooth font cache");
        FONT_WARMUP_SCHEDULED.set(false);
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            mc.execute(() -> {
                MarkdownFontManager.invalidate();
                scheduleFontPreloadIfReady("config-reloading");
            });
        } else {
            MarkdownFontManager.invalidate();
        }
    }

    public static void onClientLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        scheduleStartupWarmup();
        scheduleFontPreloadIfReady("logging-in");
    }

    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientMarkdownCache.clearSessionCache();
    }

    private static void scheduleFontPreloadIfReady(String trigger) {
        if (!QuestMarkdownClientConfig.SPEC.isLoaded()) {
            return;
        }
        if (MarkdownFontManager.isLoadedForCurrentConfig()) {
            return;
        }
        if (!FONT_WARMUP_SCHEDULED.compareAndSet(false, true)) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(MarkdownFontManager::applyPreloadedIfReady);
            }
            return;
        }
        runAsync(() -> tryTriggerFontPreload(trigger));
    }

    private static void tryTriggerFontPreload(String trigger) {
        if (!QuestMarkdownClientConfig.SPEC.isLoaded()) {
            FONT_WARMUP_SCHEDULED.set(false);
            return;
        }
        boolean prepared = MarkdownFontManager.preloadFontBytesAsync(trigger);
        if (!prepared) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            mc.execute(MarkdownFontManager::applyPreloadedIfReady);
        }
    }
}
