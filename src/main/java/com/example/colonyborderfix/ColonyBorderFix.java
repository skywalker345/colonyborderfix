package com.example.colonyborderfix;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static com.minecolonies.api.util.constant.ColonyManagerConstants.NO_COLONY_ID;

@Mod(ColonyBorderFix.MOD_ID)
public class ColonyBorderFix {
    public static final String MOD_ID = "colonyborderfix";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String PROTOCOL = "2";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(MOD_ID, "main"),
            () -> PROTOCOL,
            PROTOCOL::equals,
            PROTOCOL::equals
    );

    // dimensionId -> (colonyId -> set of chunks)
    private static final Map<String, Map<Integer, Set<ChunkPos>>> KNOWN_CHUNKS = new ConcurrentHashMap<>();
    private static boolean serverStarted = false;
    private static boolean cacheDirty = false;
    private static boolean syncDirty = false;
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
        final MinecraftServer server = event.getServer();
        loadCache(server);
        serverStarted = true;

        // Восстанавливаем/закрепляем стартовый радиус каждой колонии во всех измерениях
        for (ServerLevel level : server.getAllLevels()) {
            final String dimId = level.dimension().location().toString();
            for (IColony colony : IColonyManager.getInstance().getColonies(level)) {
                ColonyChunkReclaimer.ensureInitialColonyTerritory(
                        level,
                        colony,
                        false,
                        true,
                        (pos, ownerId) -> {
                            if (updateChunkCache(dimId, pos, ownerId)) {
                                cacheDirty = true;
                                syncDirty = true;
                            }
                        }
                );
            }
        }

        if (cacheDirty) {
            saveCache(server);
        }
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        serverStarted = false;
        if (cacheDirty) {
            saveCache(event.getServer());
        }
    }

    @SubscribeEvent
    public void onChunkLoad(ChunkEvent.Load event) {
        if (!serverStarted) return;
        if (!(event.getLevel() instanceof ServerLevel level) || !(event.getChunk() instanceof LevelChunk chunk)) {
            return;
        }

        final int ownerId = ColonyChunkReclaimer.repairAndLoadChunk(chunk, level);
        final String dimId = level.dimension().location().toString();
        if (updateChunkCache(dimId, chunk.getPos(), ownerId)) {
            cacheDirty = true;
            syncDirty = true;
        }
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && player.getServer() != null) {
            player.getServer().execute(() ->
                    sendSyncForLevel(player.serverLevel(), Collections.singletonList(player)));
        }
    }

    @SubscribeEvent
    public void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && player.getServer() != null) {
            player.getServer().execute(() ->
                    sendSyncForLevel(player.serverLevel(), Collections.singletonList(player)));
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        if (++tickCounter < 200) return;
        tickCounter = 0;

        final MinecraftServer server = event.getServer();
        if (cacheDirty) {
            saveCache(server);
        }

        if (!syncDirty) return;
        syncDirty = false;

        for (ServerLevel level : server.getAllLevels()) {
            final List<ServerPlayer> levelPlayers = level.players();
            if (!levelPlayers.isEmpty()) {
                sendSyncForLevel(level, levelPlayers);
            }
        }
    }

    private static boolean updateChunkCache(String dimId, ChunkPos pos, int ownerId) {
        final Map<Integer, Set<ChunkPos>> byColony = KNOWN_CHUNKS.computeIfAbsent(dimId, k -> new ConcurrentHashMap<>());
        boolean changed = false;

        // Удаляем чанк у прежних владельцев, если он освободился или перешёл к другой колонии
        for (Map.Entry<Integer, Set<ChunkPos>> entry : byColony.entrySet()) {
            if (entry.getKey() != ownerId && entry.getValue().remove(pos)) {
                changed = true;
            }
        }

        if (ownerId != NO_COLONY_ID) {
            final Set<ChunkPos> ownerChunks = byColony.computeIfAbsent(ownerId, k -> ConcurrentHashMap.newKeySet());
            if (ownerChunks.add(pos)) {
                changed = true;
            }
        }
        return changed;
    }

    private static void sendSyncForLevel(ServerLevel level, List<ServerPlayer> recipients) {
        if (recipients.isEmpty()) return;

        final String dimId = level.dimension().location().toString();
        final Map<Integer, Set<ChunkPos>> byColony = KNOWN_CHUNKS.getOrDefault(dimId, Collections.emptyMap());
        final List<IColony> colonies = IColonyManager.getInstance().getColonies(level);

        final List<SyncColonyChunksPacket.ColonyData> payload = new ArrayList<>(colonies.size());
        for (IColony colony : colonies) {
            final Set<ChunkPos> chunks = byColony.getOrDefault(colony.getID(), Collections.emptySet());
            final int color = colony.getTeamColonyColor().getColor() != null
                    ? colony.getTeamColonyColor().getColor()
                    : 0xAA0000;

            payload.add(new SyncColonyChunksPacket.ColonyData(
                    colony.getID(),
                    dimId,
                    colony.getName(),
                    color,
                    new ArrayList<>(chunks)
            ));
        }

        final SyncColonyChunksPacket packet = new SyncColonyChunksPacket(payload);
        for (ServerPlayer target : recipients) {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> target), packet);
        }
    }

    private static Path getCachePath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("colonyborderfix_chunks.txt");
    }

    private static void saveCache(MinecraftServer server) {
        try {
            final Path path = getCachePath(server);
            Files.createDirectories(path.getParent());
            final List<String> lines = new ArrayList<>();
            for (Map.Entry<String, Map<Integer, Set<ChunkPos>>> dimEntry : KNOWN_CHUNKS.entrySet()) {
                final String dimId = dimEntry.getKey();
                for (Map.Entry<Integer, Set<ChunkPos>> colonyEntry : dimEntry.getValue().entrySet()) {
                    for (ChunkPos pos : colonyEntry.getValue()) {
                        // Разделитель "|", так как в ResourceLocation есть ":"
                        lines.add(dimId + "|" + colonyEntry.getKey() + "|" + pos.x + "|" + pos.z);
                    }
                }
            }
            Files.write(path, lines);
            cacheDirty = false;
        } catch (Exception e) {
            LOGGER.error("Failed to save ColonyBorderFix chunk cache", e);
        }
    }

    private static void loadCache(MinecraftServer server) {
        try {
            final Path path = getCachePath(server);
            if (!Files.exists(path)) return;
            KNOWN_CHUNKS.clear();
            final String defaultDim = Level.OVERWORLD.location().toString();

            for (String line : Files.readAllLines(path)) {
                if (line.isBlank()) continue;
                final String[] pipeParts = line.split("\\|");
                if (pipeParts.length == 4) {
                    final String dimId = pipeParts[0];
                    final int id = Integer.parseInt(pipeParts[1]);
                    final int x = Integer.parseInt(pipeParts[2]);
                    final int z = Integer.parseInt(pipeParts[3]);
                    KNOWN_CHUNKS
                            .computeIfAbsent(dimId, k -> new ConcurrentHashMap<>())
                            .computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet())
                            .add(new ChunkPos(x, z));
                } else {
                    // Совместимость со старым форматом "id:x:z"
                    final String[] colonParts = line.split(":");
                    if (colonParts.length == 3) {
                        final int id = Integer.parseInt(colonParts[0]);
                        final int x = Integer.parseInt(colonParts[1]);
                        final int z = Integer.parseInt(colonParts[2]);
                        KNOWN_CHUNKS
                                .computeIfAbsent(defaultDim, k -> new ConcurrentHashMap<>())
                                .computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet())
                                .add(new ChunkPos(x, z));
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.error("Failed to load ColonyBorderFix chunk cache", e);
        }
    }
}
