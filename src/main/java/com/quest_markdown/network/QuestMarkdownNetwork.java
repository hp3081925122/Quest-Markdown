package com.quest_markdown.network;

import com.quest_markdown.QuestMarkdown;
import com.quest_markdown.client.ClientAssetCache;
import com.quest_markdown.client.ClientMarkdownCache;
import com.quest_markdown.doc.MarkdownDocumentRepository;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.ArrayList;
import java.util.List;

// 负责客户端与服务端之间的 Markdown 文档请求、同步、目录列表与重载通知
public final class QuestMarkdownNetwork {
    private static final String PROTOCOL_VERSION = "1";

    private QuestMarkdownNetwork() {
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(QuestMarkdown.MOD_ID).versioned(PROTOCOL_VERSION);
        registrar.playToServer(RequestDocPayload.TYPE, RequestDocPayload.STREAM_CODEC, QuestMarkdownNetwork::handleRequestDoc);
        registrar.playToClient(SyncDocPayload.TYPE, SyncDocPayload.STREAM_CODEC, QuestMarkdownNetwork::handleSyncDoc);
        registrar.playToServer(RequestDocListPayload.TYPE, RequestDocListPayload.STREAM_CODEC, QuestMarkdownNetwork::handleRequestDocList);
        registrar.playToClient(SyncDocListPayload.TYPE, SyncDocListPayload.STREAM_CODEC, QuestMarkdownNetwork::handleSyncDocList);
        registrar.playToServer(RequestAssetPayload.TYPE, RequestAssetPayload.STREAM_CODEC, QuestMarkdownNetwork::handleRequestAsset);
        registrar.playToClient(SyncAssetPayload.TYPE, SyncAssetPayload.STREAM_CODEC, QuestMarkdownNetwork::handleSyncAsset);
        registrar.playToClient(ReloadNoticePayload.TYPE, ReloadNoticePayload.STREAM_CODEC, QuestMarkdownNetwork::handleReloadNotice);
    }

    private static void handleRequestDoc(RequestDocPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            MarkdownDocumentRepository.LoadResult result = MarkdownDocumentRepository.loadDocument(
                    payload.docPath(),
                    payload.clientLanguage(),
                    payload.knownLastModified()
            );
            PacketDistributor.sendToPlayer(player, new SyncDocPayload(
                    payload.docPath(),
                    payload.clientLanguage(),
                    result.found(),
                    result.unchanged(),
                    result.lastModified(),
                    result.content(),
                    result.errorMessage()
            ));
        });
    }

    private static void handleSyncDoc(SyncDocPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ClientMarkdownCache.onDocumentSynced(payload));
    }

    private static void handleRequestDocList(RequestDocListPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            List<String> documents = MarkdownDocumentRepository.listDocuments();
            PacketDistributor.sendToPlayer(player, new SyncDocListPayload(documents));
        });
    }

    private static void handleSyncDocList(SyncDocListPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ClientMarkdownCache.onDocumentListSynced(payload.documents()));
    }

    private static void handleReloadNotice(ReloadNoticePayload payload, IPayloadContext context) {
        context.enqueueWork(ClientMarkdownCache::onServerReload);
    }

    private static void handleRequestAsset(RequestAssetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            MarkdownDocumentRepository.AssetLoadResult result = MarkdownDocumentRepository.loadAsset(
                    payload.assetPath(),
                    payload.docContextPath(),
                    payload.clientLanguage(),
                    payload.knownLastModified()
            );
            PacketDistributor.sendToPlayer(player, new SyncAssetPayload(
                    payload.cacheKey(),
                    payload.assetPath(),
                    result.found(),
                    result.unchanged(),
                    result.lastModified(),
                    result.bytes(),
                    result.errorMessage()
            ));
        });
    }

    private static void handleSyncAsset(SyncAssetPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> ClientAssetCache.onAssetSynced(payload));
    }

    public record RequestDocPayload(
            String docPath,
            String clientLanguage,
            long knownLastModified
    ) implements CustomPacketPayload {
        public static final Type<RequestDocPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "request_doc"));

        public static final StreamCodec<FriendlyByteBuf, RequestDocPayload> STREAM_CODEC = StreamCodec.of(
                (buf, payload) -> {
                    buf.writeUtf(payload.docPath, 512);
                    buf.writeUtf(payload.clientLanguage, 32);
                    buf.writeLong(payload.knownLastModified);
                },
                buf -> new RequestDocPayload(
                        buf.readUtf(512),
                        buf.readUtf(32),
                        buf.readLong()
                )
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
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
    ) implements CustomPacketPayload {
        public static final Type<SyncDocPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "sync_doc"));

        public static final StreamCodec<FriendlyByteBuf, SyncDocPayload> STREAM_CODEC = StreamCodec.of(
                (buf, payload) -> {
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
                },
                buf -> new SyncDocPayload(
                        buf.readUtf(512),
                        buf.readUtf(32),
                        buf.readBoolean(),
                        buf.readBoolean(),
                        buf.readLong(),
                        buf.readUtf(MarkdownDocumentRepository.MAX_SYNC_DOCUMENT_CHARS),
                        buf.readUtf(1024)
                )
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record RequestDocListPayload() implements CustomPacketPayload {
        public static final Type<RequestDocListPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "request_doc_list"));

        public static final StreamCodec<FriendlyByteBuf, RequestDocListPayload> STREAM_CODEC = StreamCodec.of(
                (buf, payload) -> {
                },
                buf -> new RequestDocListPayload()
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SyncDocListPayload(List<String> documents) implements CustomPacketPayload {
        public static final Type<SyncDocListPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "sync_doc_list"));

        public static final StreamCodec<FriendlyByteBuf, SyncDocListPayload> STREAM_CODEC = StreamCodec.of(
                (buf, payload) -> {
                    int count = Math.min(payload.documents.size(), MarkdownDocumentRepository.MAX_LISTED_DOCUMENTS);
                    buf.writeVarInt(count);
                    for (int i = 0; i < count; i++) {
                        buf.writeUtf(payload.documents.get(i), 512);
                    }
                },
                buf -> {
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
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record RequestAssetPayload(
            String cacheKey,
            String assetPath,
            String docContextPath,
            String clientLanguage,
            long knownLastModified
    ) implements CustomPacketPayload {
        public static final Type<RequestAssetPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "request_asset"));

        public static final StreamCodec<FriendlyByteBuf, RequestAssetPayload> STREAM_CODEC = StreamCodec.of(
                (buf, payload) -> {
                    buf.writeUtf(payload.cacheKey, 768);
                    buf.writeUtf(payload.assetPath, 512);
                    buf.writeUtf(payload.docContextPath, 512);
                    buf.writeUtf(payload.clientLanguage, 32);
                    buf.writeLong(payload.knownLastModified);
                },
                buf -> new RequestAssetPayload(
                        buf.readUtf(768),
                        buf.readUtf(512),
                        buf.readUtf(512),
                        buf.readUtf(32),
                        buf.readLong()
                )
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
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
    ) implements CustomPacketPayload {
        public static final Type<SyncAssetPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "sync_asset"));

        public static final StreamCodec<FriendlyByteBuf, SyncAssetPayload> STREAM_CODEC = StreamCodec.of(
                (buf, payload) -> {
                    buf.writeUtf(payload.cacheKey, 768);
                    buf.writeUtf(payload.assetPath, 512);
                    buf.writeBoolean(payload.found);
                    buf.writeBoolean(payload.unchanged);
                    buf.writeLong(payload.lastModified);
                    buf.writeByteArray(payload.bytes);
                    buf.writeUtf(payload.errorMessage, 1024);
                },
                buf -> new SyncAssetPayload(
                        buf.readUtf(768),
                        buf.readUtf(512),
                        buf.readBoolean(),
                        buf.readBoolean(),
                        buf.readLong(),
                        buf.readByteArray(16777216),
                        buf.readUtf(1024)
                )
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ReloadNoticePayload() implements CustomPacketPayload {
        public static final Type<ReloadNoticePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(QuestMarkdown.MOD_ID, "reload_notice"));

        public static final StreamCodec<FriendlyByteBuf, ReloadNoticePayload> STREAM_CODEC = StreamCodec.of(
                (buf, payload) -> {
                },
                buf -> new ReloadNoticePayload()
        );

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
