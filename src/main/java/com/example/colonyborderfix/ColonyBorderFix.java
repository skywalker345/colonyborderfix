package com.example.colonyborderfix;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.*;

@Mod(ColonyBorderFix.MOD_ID)
public class ColonyBorderFix {
    public static final String MOD_ID = "colonyborderfix";
    private static final String PROTOCOL = "1";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(MOD_ID, "main"),
            () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals
    );

    private int tickCounter = 0;

    public ColonyBorderFix() {
        CHANNEL.messageBuilder(SyncColonyChunksPacket.class, 0, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(SyncColonyChunksPacket::encode)
                .decoder(SyncColonyChunksPacket::decode)
                .consumerMainThread(SyncColonyChunksPacket::handle)
                .add();

        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
       if (event.getEntity() instanceof ServerPlayer player && player.getServer() != null) {
    player.getServer().execute(() -> sendSyncToPlayer(player));
}

// В методе sendSyncToPlayer при переборе чанков вокруг colony.getCenter():
BlockPos checkPos = new BlockPos((cx << 4) + 8, 64, (cz << 4) + 8);
if (!level.isLoaded(checkPos)) {
    continue; // Пропускаем выгруженные чанки — сервер больше не будет зависать
}
IColony found = IColonyManager.getInstance().getColonyByPosFromWorld(level, checkPos);
        }
    }

    // Периодическая ресинхронизация раз в 15 секунд (300 тиков), чтобы новые башни сразу появлялись на карте
    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (++tickCounter < 300) return;
        tickCounter = 0;

        for (ServerPlayer player : event.getServer().getPlayerList().getPlayers()) {
            sendSyncToPlayer(player);
        }
    }

    public static void sendSyncToPlayer(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        List<IColony> colonies = IColonyManager.getInstance().getColonies(level);
        List<SyncColonyChunksPacket.ColonyData> payload = new ArrayList<>();

        for (IColony colony : colonies) {
            // Получаем актуальный набор чанков, закреплённых за колонией на сервере
            Set<ChunkPos> claimed = new HashSet<>();
            // Проверяем чанки в радиусе границ колонии через серверный менеджер (источник истины для /mc colony info)
            ChunkPos center = new ChunkPos(colony.getCenter());
            int searchRadius = 40; // при необходимости увеличьте под размер вашей империи

            for (int dx = -searchRadius; dx <= searchRadius; dx++) {
                for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                    ChunkPos pos = new ChunkPos(center.x + dx, center.z + dz);
                    IColony owner = IColonyManager.getInstance().getColonyByPosFromWorld(level, pos.getWorldPosition());
                    if (owner != null && owner.getID() == colony.getID()) {
                        claimed.add(pos);
                    }
                }
            }

            int color = colony.getTeamColonyColor().getColor() != null
                    ? colony.getTeamColonyColor().getColor()
                    : 0xAA0000;

            payload.add(new SyncColonyChunksPacket.ColonyData(
                    colony.getID(),
                    colony.getName(),
                    color,
                    new ArrayList<>(claimed)
            ));
        }

        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new SyncColonyChunksPacket(payload));
    }
}
