package com.quest_markdown.client;

import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.markdown.LatexMathRenderer;
import com.quest_markdown.client.markdown.MarkdownFontManager;
import com.quest_markdown.client.markdown.MermaidFlowchartRenderer;
import com.quest_markdown.config.QuestMarkdownClientConfig;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

// 客户端后台预热与异步任务调度器：提前预读系统字体、初始化 JLaTeXMath 与 Mermaid AWT 字体，并承载文档与图片后台解码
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

    // 统一在客户端初始化时注册所有仅客户端事件，避免服务端类加载阶段触碰客户端事件类签名
    public static void registerClientListeners(net.neoforged.bus.api.IEventBus modEventBus) {
        modEventBus.addListener(QuestMarkdownEditorMenu::clientSetup);
        modEventBus.addListener(QuestMarkdownClientWarmup::onClientConfigLoading);
        modEventBus.addListener(QuestMarkdownClientWarmup::onClientConfigReloading);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(QuestMarkdownClientWarmup::onClientLoggingIn);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(QuestMarkdownClientWarmup::onClientLoggingOut);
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
                // 若客户端配置已就绪且尚未调度字体预读，优先预读字体文件，缩短进入存档后的首个文档显示延迟
                if (QuestMarkdownClientConfig.SPEC.isLoaded() && FONT_WARMUP_SCHEDULED.compareAndSet(false, true)) {
                    tryTriggerFontPreload("startup");
                }
                LatexMathRenderer.warmup();
                MermaidFlowchartRenderer.warmup();
                double totalMs = (System.nanoTime() - totalStart) / 1_000_000.0D;
                QuestMarkdown.LOGGER.info(
                        "Quest Markdown background engine warmup finished in {} ms",
                        String.format(java.util.Locale.ROOT, "%.2f", totalMs)
                );
            });
        }
        // 在主线程空闲帧检查配置与 Font 就绪情况，尽早完成轻量 95-ASCII FontSet 装配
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
        // 切换或退出存档仅清理会话级文档与资产缓存，保留已预热的字体、JLaTeXMath 与 Mermaid 引擎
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
            // 即使后台预读已调度，进入主菜单/进档时也尝试在主线程消费已读完的缓冲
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
