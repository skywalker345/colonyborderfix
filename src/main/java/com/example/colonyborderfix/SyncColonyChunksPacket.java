package com.example.colonyborderfix;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

public class SyncColonyChunksPacket {
    public record ColonyData(int id, String dimension, String name, int color, List<ChunkPos> chunks) {}

    private final List<ColonyData> colonies;

    public SyncColonyChunksPacket(List<ColonyData> colonies) {
        this.colonies = colonies;
    }

    public static void encode(SyncColonyChunksPacket msg, FriendlyByteBuf buf) {
        buf.writeInt(msg.colonies.size());
        for (ColonyData data : msg.colonies) {
            buf.writeInt(data.id());
            buf.writeUtf(data.dimension());
            buf.writeUtf(data.name());
            buf.writeInt(data.color());
            buf.writeInt(data.chunks().size());
            for (ChunkPos pos : data.chunks()) {
                buf.writeChunkPos(pos);
            }
        }
    }

    public static SyncColonyChunksPacket decode(FriendlyByteBuf buf) {
        int count = buf.readInt();
        List<ColonyData> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int id = buf.readInt();
            String dimension = buf.readUtf();
            String name = buf.readUtf();
            int color = buf.readInt();
            int chunkCount = buf.readInt();
            List<ChunkPos> chunks = new ArrayList<>(chunkCount);
            for (int j = 0; j < chunkCount; j++) {
                chunks.add(buf.readChunkPos());
            }
            list.add(new ColonyData(id, dimension, name, color, chunks));
        }
        return new SyncColonyChunksPacket(list);
    }

    public static void handle(SyncColonyChunksPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> JourneyMapColonyOverlay.updateColonies(msg.colonies));
        ctx.get().setPacketHandled(true);
    }
}
