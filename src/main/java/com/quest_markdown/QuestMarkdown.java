package com.quest_markdown;

import com.mojang.logging.LogUtils;
import com.quest_markdown.client.QuestMarkdownClientWarmup;
import com.quest_markdown.config.QuestMarkdownClientConfig;
import com.quest_markdown.config.QuestMarkdownConfig;
import com.quest_markdown.doc.MarkdownDocumentRepository;
import com.quest_markdown.network.QuestMarkdownNetwork;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

@Mod(QuestMarkdown.MOD_ID)
public final class QuestMarkdown {
    public static final String MOD_ID = "quest_markdown";
    public static final Logger LOGGER = LogUtils.getLogger();

    public QuestMarkdown() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, QuestMarkdownConfig.SPEC);
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, QuestMarkdownClientConfig.SPEC);
        QuestMarkdownNetwork.register();
        MinecraftForge.EVENT_BUS.addListener(this::onServerStarted);
        MinecraftForge.EVENT_BUS.addListener(this::onRegisterCommands);
        DistExecutor.unsafeRunWhenOn(
                Dist.CLIENT,
                () -> () -> QuestMarkdownClientWarmup.registerClientListeners(FMLJavaModLoadingContext.get().getModEventBus())
        );
    }

    private void onServerStarted(ServerStartedEvent event) {
        MarkdownDocumentRepository.ensureDocsDirectory();
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("quest_markdown")
                        .then(Commands.literal("reload")
                                .requires(source -> source.hasPermission(2))
                                .executes(context -> {
                                    MarkdownDocumentRepository.ensureDocsDirectory();
                                    QuestMarkdownNetwork.sendToAll(new QuestMarkdownNetwork.ReloadNoticePayload());
                                    context.getSource().sendSuccess(
                                            () -> Component.literal("Reloaded Quest Markdown documents."),
                                            true
                                    );
                                    return 1;
                                }))
        );
    }
}
