package com.example.colonyborderfix;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Mod(ColonyBorderFix.MOD_ID)
public class ColonyBorderFix {
    public static final String MOD_ID = "colonyborderfix";
    // Жёсткое соответствие: 1 чанк -> 1 ID колонии (исключает любые наложения)
    private static final Map<ChunkPos, Integer> CHUNK_OWNER = new ConcurrentHashMap<>();
    private int tickCounter = 0;

    public ColonyBorderFix(IEventBus modEventBus) {
        modEventBus.addListener(this::registerPayloads);
        NeoForge.EVENT_BUS.register(this);
    }

    private void registerPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1");
        registrar.playToClient(
                SyncColonyChunksPacket.TYPE,
                SyncColonyChunksPacket.STREAM_CODEC,
                SyncColonyChunksPacket::handle
        );
    }

    @SubscribeEvent
    public void onServerStarted(ServerStartedEvent event) {
        loadCache(event.getServer());
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && player.getServer() != null) {
            player.getServer().execute(() ->
                    scanAndSync(player.serverLevel(), Collections.singletonList(player))
            );
        }
    }

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        if (++tickCounter < 200) return;
        tickCounter = 0;

        MinecraftServer server = event.getServer();
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) return;

        scanAndSync(server.overworld(), players);
    }

    private static void scanAndSync(ServerLevel level, List<ServerPlayer> recipients) {
        List<IColony> colonies = IColonyManager.getInstance().getColonies(level);
        boolean updated = false;

        // 1. Сканируем загруженные чанки вокруг ратуш
        for (IColony colony : colonies) {
            ChunkPos center = new ChunkPos(colony.getCenter());
            int radius = 64;

            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    ChunkPos pos = new ChunkPos(center.x + dx, center.z + dz);
                    if (!level.hasChunk(pos.x, pos.z)) continue;
                    IColony owner = IColonyManager.getInstance().getColonyByPosFromWorld(level, pos.getWorldPosition());
                    if (owner != null) {
                        Integer prev = CHUNK_OWNER.put(pos, owner.getID());
                        if (!Objects.equals(prev, owner.getID())) updated = true;
                    }
                }
            }
        }

        // 2. Сканируем загруженные чанки вокруг игроков (приоритет у текущего владельца MineColonies)
        for (ServerPlayer p : level.players()) {
            ChunkPos pPos = p.chunkPosition();
            for (int dx = -16; dx <= 16; dx++) {
                for (int dz = -16; dz <= 16; dz++) {
                    ChunkPos pos = new ChunkPos(pPos.x + dx, pPos.z + dz);
                    if (!level.hasChunk(pos.x, pos.z)) continue;
                    IColony owner = IColonyManager.getInstance().getColonyByPosFromWorld(level, pos.getWorldPosition());
                    if (owner != null) {
                        Integer prev = CHUNK_OWNER.put(pos, owner.getID());
                        if (!Objects.equals(prev, owner.getID())) updated = true;
                    }
                }
            }
        }

        if (updated && level.getServer() != null) {
            saveCache(level.getServer());
        }

        // 3. Группируем чанки строго по одному владельцу
        Map<Integer, List<ChunkPos>> grouped = new HashMap<>();
        for (Map.Entry<ChunkPos, Integer> entry : CHUNK_OWNER.entrySet()) {
            grouped.computeIfAbsent(entry.getValue(), k -> new ArrayList<>()).add(entry.getKey());
        }

        List<SyncColonyChunksPacket.ColonyData> payload = new ArrayList<>();
        for (IColony colony : colonies) {
            List<ChunkPos> chunks = grouped.getOrDefault(colony.getID(), Collections.emptyList());
            Integer teamColor = colony.getTeamColonyColor().getColor();
            int color = (teamColor != null) ? teamColor : 0xAA0000;

            payload.add(new SyncColonyChunksPacket.ColonyData(
                    colony.getID(),
                    colony.getName(),
                    color,
                    chunks
            ));
        }

        SyncColonyChunksPacket packet = new SyncColonyChunksPacket(payload);
        for (ServerPlayer target : recipients) {
            PacketDistributor.sendToPlayer(target, packet);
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
            for (Map.Entry<ChunkPos, Integer> entry : CHUNK_OWNER.entrySet()) {
                ChunkPos pos = entry.getKey();
                lines.add(entry.getValue() + ":" + pos.x + ":" + pos.z);
            }
            Files.write(path, lines);
        } catch (Exception ignored) {
        }
    }

    private static void loadCache(MinecraftServer server) {
        try {
            Path path = getCachePath(server);
            if (!Files.exists(path)) return;
            CHUNK_OWNER.clear();
            for (String line : Files.readAllLines(path)) {
                String[] parts = line.split(":");
                if (parts.length == 3) {
                    int id = Integer.parseInt(parts[0]);
                    int x = Integer.parseInt(parts[1]);
                    int z = Integer.parseInt(parts[2]);
                    // При дубле в файле сохраняется только одна запись на чанк
                    CHUNK_OWNER.put(new ChunkPos(x, z), id);
                }
            }
        } catch (Exception ignored) {
        }
    }
}
