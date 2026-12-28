package com.example.colonyborderfix;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

public record SyncColonyChunksPacket(List<ColonyData> colonies) implements CustomPacketPayload {
    public record ColonyData(int id, String dimension, String name, int color, List<ChunkPos> chunks) {}

    public static final Type<SyncColonyChunksPacket> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(ColonyBorderFix.MOD_ID, "sync_colony_chunks"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncColonyChunksPacket> STREAM_CODEC =
            StreamCodec.of(SyncColonyChunksPacket::encode, SyncColonyChunksPacket::decode);

    @Override
    @NotNull
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void encode(final RegistryFriendlyByteBuf buf, final SyncColonyChunksPacket msg) {
        buf.writeVarInt(msg.colonies.size());
        for (final ColonyData data : msg.colonies) {
            buf.writeVarInt(data.id());
            buf.writeUtf(data.dimension());
            buf.writeUtf(data.name());
            buf.writeInt(data.color());
            buf.writeVarInt(data.chunks().size());
            for (final ChunkPos pos : data.chunks()) {
                buf.writeChunkPos(pos);
            }
        }
    }

    private static SyncColonyChunksPacket decode(final RegistryFriendlyByteBuf buf) {
        final int count = buf.readVarInt();
        final List<ColonyData> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            final int id = buf.readVarInt();
            final String dimension = buf.readUtf();
            final String name = buf.readUtf();
            final int color = buf.readInt();
            final int chunkCount = buf.readVarInt();
            final List<ChunkPos> chunks = new ArrayList<>(chunkCount);
            for (int j = 0; j < chunkCount; j++) {
                chunks.add(buf.readChunkPos());
            }
            list.add(new ColonyData(id, dimension, name, color, chunks));
        }
        return new SyncColonyChunksPacket(list);
    }
}
