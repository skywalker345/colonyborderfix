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
    private static final Map<Integer, Set<ChunkPos>> KNOWN_CHUNKS = new ConcurrentHashMap<>();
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
            Integer teamColor = colony.getTeamColonyColor().getColor();
            int color = (teamColor != null) ? teamColor : 0xAA0000;

            payload.add(new SyncColonyChunksPacket.ColonyData(
                    colony.getID(),
                    colony.getName(),
                    color,
                    new ArrayList<>(chunks)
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
