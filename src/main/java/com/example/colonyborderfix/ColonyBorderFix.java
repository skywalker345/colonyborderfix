package com.example.colonyborderfix;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Mod(ColonyBorderFix.MOD_ID)
public class ColonyBorderFix {
    public static final String MOD_ID = "colonyborderfix";
    private static final String PROTOCOL = "1";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(MOD_ID, "main"),
            () -> PROTOCOL,
            PROTOCOL::equals,
            PROTOCOL::equals
    );

    private static final Map<Integer, Set<ChunkPos>> KNOWN_CHUNKS = new ConcurrentHashMap<>();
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
    public void onServerStarted(ServerStartedEvent event) {
        loadCache(event.getServer());
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && player.getServer() != null) {
            player.getServer().execute(() -> {
                scanAndSync(player.serverLevel(), Collections.singletonList(player));
            });
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (++tickCounter < 200) return;
        tickCounter = 0;

        MinecraftServer server = event.getServer();
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) return;

        ServerLevel overworld = server.overworld();
        scanAndSync(overworld, players);
    }

    private static void scanAndSync(ServerLevel level, List<ServerPlayer> recipients) {
        List<IColony> colonies = IColonyManager.getInstance().getColonies(level);
        boolean updated = false;

        for (IColony colony : colonies) {
            Set<ChunkPos> cached = KNOWN_CHUNKS.computeIfAbsent(colony.getID(), k -> ConcurrentHashMap.newKeySet());
            ChunkPos center = new ChunkPos(colony.getCenter());
            int radius = 64;

            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    ChunkPos pos = new ChunkPos(center.x + dx, center.z + dz);
                    if (cached.contains(pos) || !level.hasChunk(pos.x, pos.z)) continue;
                    IColony owner = IColonyManager.getInstance().getColonyByPosFromWorld(level, pos.getWorldPosition());
                    if (owner != null && owner.getID() == colony.getID()) {
                        if (cached.add(pos)) updated = true;
                    }
                }
            }
        }

        for (ServerPlayer p : level.players()) {
            ChunkPos pPos = p.chunkPosition();
            for (int dx = -16; dx <= 16; dx++) {
                for (int dz = -16; dz <= 16; dz++) {
                    ChunkPos pos = new ChunkPos(pPos.x + dx, pPos.z + dz);
                    if (!level.hasChunk(pos.x, pos.z)) continue;
                    IColony owner = IColonyManager.getInstance().getColonyByPosFromWorld(level, pos.getWorldPosition());
                    if (owner != null) {
                        Set<ChunkPos> cached = KNOWN_CHUNKS.computeIfAbsent(owner.getID(), k -> ConcurrentHashMap.newKeySet());
                        if (cached.add(pos)) updated = true;
                    }
                }
            }
        }

        if (updated && level.getServer() != null) {
            saveCache(level.getServer());
        }

        List<SyncColonyChunksPacket.ColonyData> payload = new ArrayList<>();
        for (IColony colony : colonies) {
            Set<ChunkPos> chunks = KNOWN_CHUNKS.getOrDefault(colony.getID(), Collections.emptySet());
            int color = colony.getTeamColonyColor().getColor() != null
                    ? colony.getTeamColonyColor().getColor()
                    : 0xAA0000;

            payload.add(new SyncColonyChunksPacket.ColonyData(
                    colony.getID(),
                    colony.getName(),
                    color,
                    new ArrayList<>(chunks)
            ));
        }

        for (ServerPlayer target : recipients) {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> target), new SyncColonyChunksPacket(payload));
        }
    }

    private static Path getCachePath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("colonyborderfix_chunks.txt");
    }

    private static void saveCache(MinecraftServer server) {
        try {
            Path path = getCachePath(server);
            Files.createDirectories(path.getParent());
            List<String> lines = new ArrayList<>();
            for (Map.Entry<Integer, Set<ChunkPos>> entry : KNOWN_CHUNKS.entrySet()) {
                for (ChunkPos pos : entry.getValue()) {
                    lines.add(entry.getKey() + ":" + pos.x + ":" + pos.z);
                }
            }
            Files.write(path, lines);
        } catch (Exception ignored) {
        }
    }

    private static void loadCache(MinecraftServer server) {
        try {
            Path path = getCachePath(server);
            if (!Files.exists(path)) return;
            KNOWN_CHUNKS.clear();
            for (String line : Files.readAllLines(path)) {
                String[] parts = line.split(":");
                if (parts.length == 3) {
                    int id = Integer.parseInt(parts[0]);
                    int x = Integer.parseInt(parts[1]);
                    int z = Integer.parseInt(parts[2]);
                    KNOWN_CHUNKS.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet()).add(new ChunkPos(x, z));
                }
            }
        } catch (Exception ignored) {
        }
    }
}
