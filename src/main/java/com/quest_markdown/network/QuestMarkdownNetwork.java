package com.quest_markdown.network;

import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.ClientAssetCache;
import com.quest_markdown.client.ClientMarkdownCache;
import com.quest_markdown.doc.MarkdownDocumentRepository;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

// 负责客户端与服务端之间的 Markdown 文档请求、同步、本地资产同步、目录列表与重载通知（Forge 1.20.1 SimpleChannel）
public final class QuestMarkdownNetwork {
    private static final String PROTOCOL_VERSION = "1";
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(QuestMarkdown.MOD_ID, "main"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals
    );

    private static boolean registered = false;

    private QuestMarkdownNetwork() {
    }

    public static synchronized void register() {
        if (registered) {
            return;
        }
        registered = true;
        int id = 0;

        CHANNEL.registerMessage(
                id++,
                RequestDocPayload.class,
                RequestDocPayload::encode,
                RequestDocPayload::decode,
                QuestMarkdownNetwork::handleRequestDoc,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );
        CHANNEL.registerMessage(
                id++,
                SyncDocPayload.class,
                SyncDocPayload::encode,
                SyncDocPayload::decode,
                QuestMarkdownNetwork::handleSyncDoc,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT)
        );
        CHANNEL.registerMessage(
                id++,
                RequestDocListPayload.class,
                RequestDocListPayload::encode,
                RequestDocListPayload::decode,
                QuestMarkdownNetwork::handleRequestDocList,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );
        CHANNEL.registerMessage(
                id++,
                SyncDocListPayload.class,
                SyncDocListPayload::encode,
                SyncDocListPayload::decode,
                QuestMarkdownNetwork::handleSyncDocList,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT)
        );
        CHANNEL.registerMessage(
                id++,
                RequestAssetPayload.class,
                RequestAssetPayload::encode,
                RequestAssetPayload::decode,
                QuestMarkdownNetwork::handleRequestAsset,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );
        CHANNEL.registerMessage(
                id++,
                SyncAssetPayload.class,
                SyncAssetPayload::encode,
                SyncAssetPayload::decode,
                QuestMarkdownNetwork::handleSyncAsset,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT)
        );
        CHANNEL.registerMessage(
                id++,
                ReloadNoticePayload.class,
                ReloadNoticePayload::encode,
                ReloadNoticePayload::decode,
                QuestMarkdownNetwork::handleReloadNotice,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT)
        );
    }

    public static void sendToServer(Object message) {
        CHANNEL.sendToServer(message);
    }

    public static void sendToPlayer(ServerPlayer player, Object message) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), message);
    }

    public static void sendToAll(Object message) {
        CHANNEL.send(PacketDistributor.ALL.noArg(), message);
    }

    private static void handleRequestDoc(RequestDocPayload payload, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player == null) {
                return;
            }
            MarkdownDocumentRepository.LoadResult result = MarkdownDocumentRepository.loadDocument(
                    payload.docPath(),
                    payload.clientLanguage(),
                    payload.knownLastModified()
            );
            sendToPlayer(player, new SyncDocPayload(
                    payload.docPath(),
                    payload.clientLanguage(),
                    result.found(),
                    result.unchanged(),
                    result.lastModified(),
                    result.content(),
                    result.errorMessage()
            ));
        });
        ctx.setPacketHandled(true);
    }

    private static void handleSyncDoc(SyncDocPayload payload, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientMarkdownCache.onDocumentSynced(payload)));
        ctx.setPacketHandled(true);
    }

    private static void handleRequestDocList(RequestDocListPayload payload, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player == null) {
                return;
            }
            List<String> documents = MarkdownDocumentRepository.listDocuments();
            sendToPlayer(player, new SyncDocListPayload(documents));
        });
        ctx.setPacketHandled(true);
    }

    private static void handleSyncDocList(SyncDocListPayload payload, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientMarkdownCache.onDocumentListSynced(payload.documents())));
        ctx.setPacketHandled(true);
    }

    private static void handleRequestAsset(RequestAssetPayload payload, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer player = ctx.getSender();
            if (player == null) {
                return;
            }
            MarkdownDocumentRepository.AssetLoadResult result = MarkdownDocumentRepository.loadAsset(
                    payload.assetPath(),
                    payload.docContextPath(),
                    payload.clientLanguage(),
                    payload.knownLastModified()
            );
            sendToPlayer(player, new SyncAssetPayload(
                    payload.cacheKey(),
                    payload.assetPath(),
                    result.found(),
                    result.unchanged(),
                    result.lastModified(),
                    result.bytes(),
                    result.errorMessage()
            ));
        });
        ctx.setPacketHandled(true);
    }

    private static void handleSyncAsset(SyncAssetPayload payload, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientAssetCache.onAssetSynced(payload)));
        ctx.setPacketHandled(true);
    }

    private static void handleReloadNotice(ReloadNoticePayload payload, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> ClientMarkdownCache::onServerReload));
        ctx.setPacketHandled(true);
    }

    public record RequestDocPayload(String docPath, String clientLanguage, long knownLastModified) {
        public static void encode(RequestDocPayload payload, FriendlyByteBuf buf) {
            buf.writeUtf(payload.docPath, 512);
            buf.writeUtf(payload.clientLanguage, 32);
            buf.writeLong(payload.knownLastModified);
        }

        public static RequestDocPayload decode(FriendlyByteBuf buf) {
            return new RequestDocPayload(buf.readUtf(512), buf.readUtf(32), buf.readLong());
        }
    }

    public record SyncDocPayload(
            String docPath,
            String clientLanguage,
            boolean found,
            boolean unchanged,
            long lastModified,
            String content,
            String errorMessage
    ) {
        public static void encode(SyncDocPayload payload, FriendlyByteBuf buf) {
            buf.writeUtf(payload.docPath, 512);
            buf.writeUtf(payload.clientLanguage, 32);
            buf.writeBoolean(payload.found);
            buf.writeBoolean(payload.unchanged);
            buf.writeLong(payload.lastModified);
            String safeContent = payload.content.length() > MarkdownDocumentRepository.MAX_SYNC_DOCUMENT_CHARS
                    ? payload.content.substring(0, MarkdownDocumentRepository.MAX_SYNC_DOCUMENT_CHARS)
                    : payload.content;
            buf.writeUtf(safeContent, MarkdownDocumentRepository.MAX_SYNC_DOCUMENT_CHARS);
            buf.writeUtf(payload.errorMessage, 1024);
        }

        public static SyncDocPayload decode(FriendlyByteBuf buf) {
            return new SyncDocPayload(
                    buf.readUtf(512),
                    buf.readUtf(32),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readLong(),
                    buf.readUtf(MarkdownDocumentRepository.MAX_SYNC_DOCUMENT_CHARS),
                    buf.readUtf(1024)
            );
        }
    }

    public record RequestDocListPayload() {
        public static void encode(RequestDocListPayload payload, FriendlyByteBuf buf) {
        }

        public static RequestDocListPayload decode(FriendlyByteBuf buf) {
            return new RequestDocListPayload();
        }
    }

    public record SyncDocListPayload(List<String> documents) {
        public static void encode(SyncDocListPayload payload, FriendlyByteBuf buf) {
            int count = Math.min(payload.documents.size(), MarkdownDocumentRepository.MAX_LISTED_DOCUMENTS);
            buf.writeVarInt(count);
            for (int i = 0; i < count; i++) {
                buf.writeUtf(payload.documents.get(i), 512);
            }
        }

        public static SyncDocListPayload decode(FriendlyByteBuf buf) {
            int count = buf.readVarInt();
            if (count < 0 || count > MarkdownDocumentRepository.MAX_LISTED_DOCUMENTS) {
                throw new IllegalArgumentException("Document list size out of bounds: " + count);
            }
            List<String> docs = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                docs.add(buf.readUtf(512));
            }
            return new SyncDocListPayload(docs);
        }
    }

    public record RequestAssetPayload(
            String cacheKey,
            String assetPath,
            String docContextPath,
            String clientLanguage,
            long knownLastModified
    ) {
        public static void encode(RequestAssetPayload payload, FriendlyByteBuf buf) {
            buf.writeUtf(payload.cacheKey, 768);
            buf.writeUtf(payload.assetPath, 512);
            buf.writeUtf(payload.docContextPath, 512);
            buf.writeUtf(payload.clientLanguage, 32);
            buf.writeLong(payload.knownLastModified);
        }

        public static RequestAssetPayload decode(FriendlyByteBuf buf) {
            return new RequestAssetPayload(
                    buf.readUtf(768),
                    buf.readUtf(512),
                    buf.readUtf(512),
                    buf.readUtf(32),
                    buf.readLong()
            );
        }
    }

    public record SyncAssetPayload(
            String cacheKey,
            String assetPath,
            boolean found,
            boolean unchanged,
            long lastModified,
            byte[] bytes,
            String errorMessage
    ) {
        public static void encode(SyncAssetPayload payload, FriendlyByteBuf buf) {
            buf.writeUtf(payload.cacheKey, 768);
            buf.writeUtf(payload.assetPath, 512);
            buf.writeBoolean(payload.found);
            buf.writeBoolean(payload.unchanged);
            buf.writeLong(payload.lastModified);
            buf.writeByteArray(payload.bytes);
            buf.writeUtf(payload.errorMessage, 1024);
        }

        public static SyncAssetPayload decode(FriendlyByteBuf buf) {
            return new SyncAssetPayload(
                    buf.readUtf(768),
                    buf.readUtf(512),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readLong(),
                    buf.readByteArray(16777216),
                    buf.readUtf(1024)
            );
        }
    }

    public record ReloadNoticePayload() {
        public static void encode(ReloadNoticePayload payload, FriendlyByteBuf buf) {
        }

        public static ReloadNoticePayload decode(FriendlyByteBuf buf) {
            return new ReloadNoticePayload();
        }
    }
}
