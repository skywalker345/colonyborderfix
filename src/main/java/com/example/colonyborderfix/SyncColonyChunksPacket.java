package com.example.colonyborderfix;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.ArrayList;
import java.util.List;

public record SyncColonyChunksPacket(List<ColonyData> colonies) implements CustomPacketPayload {

    public static final Type<SyncColonyChunksPacket> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ColonyBorderFix.MOD_ID, "sync_colony_chunks")
    );

    public static final StreamCodec<FriendlyByteBuf, SyncColonyChunksPacket> STREAM_CODEC =
            StreamCodec.of(SyncColonyChunksPacket::encode, SyncColonyChunksPacket::decode);

    public record ColonyData(int id, String name, int color, List<ChunkPos> chunks) {}

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void encode(FriendlyByteBuf buf, SyncColonyChunksPacket packet) {
        buf.writeVarInt(packet.colonies.size());
        for (ColonyData data : packet.colonies) {
            buf.writeVarInt(data.id());
            buf.writeUtf(data.name());
            buf.writeInt(data.color());
            buf.writeVarInt(data.chunks().size());
            for (ChunkPos pos : data.chunks()) {
                buf.writeInt(pos.x);
                buf.writeInt(pos.z);
            }
        }
    }

    public static SyncColonyChunksPacket decode(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        List<ColonyData> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int id = buf.readVarInt();
            String name = buf.readUtf();
            int color = buf.readInt();
            int chunkCount = buf.readVarInt();
            List<ChunkPos> chunks = new ArrayList<>(chunkCount);
            for (int j = 0; j < chunkCount; j++) {
                chunks.add(new ChunkPos(buf.readInt(), buf.readInt()));
            }
            list.add(new ColonyData(id, name, color, chunks));
        }
        return new SyncColonyChunksPacket(list);
    }

    public static void handle(SyncColonyChunksPacket packet, IPayloadContext context) {
        context.enqueueWork(() -> JourneyMapColonyOverlay.updateColonies(packet.colonies()));
    }
}
