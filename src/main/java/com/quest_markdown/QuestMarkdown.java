package com.quest_markdown;

import com.mojang.logging.LogUtils;
import com.quest_markdown.client.QuestMarkdownClientWarmup;
import com.quest_markdown.config.QuestMarkdownClientConfig;
import com.quest_markdown.config.QuestMarkdownConfig;
import com.quest_markdown.doc.MarkdownDocumentRepository;
import com.quest_markdown.network.QuestMarkdownNetwork;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;

@Mod(QuestMarkdown.MOD_ID)
public final class QuestMarkdown {
    public static final String MOD_ID = "quest_markdown";
    public static final Logger LOGGER = LogUtils.getLogger();

    public QuestMarkdown(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, QuestMarkdownConfig.SPEC);
        modContainer.registerConfig(ModConfig.Type.CLIENT, QuestMarkdownClientConfig.SPEC);
        modEventBus.addListener(QuestMarkdownNetwork::register);
        if (FMLEnvironment.getDist() == Dist.CLIENT) {
            QuestMarkdownClientWarmup.registerClientListeners(modEventBus);
        }
        NeoForge.EVENT_BUS.addListener(this::onServerStarted);
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
    }

    private void onServerStarted(ServerStartedEvent event) {
        MarkdownDocumentRepository.ensureDocsDirectory();
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("quest_markdown")
                        .then(Commands.literal("reload")
                                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                                .executes(context -> {
                                    MarkdownDocumentRepository.ensureDocsDirectory();
                                    PacketDistributor.sendToAllPlayers(new QuestMarkdownNetwork.ReloadNoticePayload());
                                    context.getSource().sendSuccess(
                                            () -> Component.literal("Reloaded Quest Markdown documents."),
                                            true
                                    );
                                    return 1;
                                }))
        );
    }
}
