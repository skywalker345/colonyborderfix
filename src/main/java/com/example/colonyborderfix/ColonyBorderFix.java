package com.example.colonyborderfix;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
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

    // dimensionId -> (colonyId -> set of chunks)
    private static final Map<String, Map<Integer, Set<ChunkPos>>> KNOWN_CHUNKS = new ConcurrentHashMap<>();
    private static boolean serverStarted = false;
    private static boolean cacheDirty = false;
    private static boolean syncDirty = false;
    private int tickCounter = 0;

    public ColonyBorderFix(final IEventBus modEventBus) {
        modEventBus.addListener(this::registerPayloads);
        NeoForge.EVENT_BUS.register(this);
    }

    private void registerPayloads(final RegisterPayloadHandlersEvent event) {
        final PayloadRegistrar registrar = event.registrar(PROTOCOL);
        if (FMLEnvironment.dist == Dist.CLIENT) {
            registrar.playToClient(
                    SyncColonyChunksPacket.TYPE,
                    SyncColonyChunksPacket.STREAM_CODEC,
                    ClientPayloadHandler::handle
            );
        } else {
            // На выделенном сервере не ссылаемся на клиентские классы JourneyMap
            registrar.playToClient(
                    SyncColonyChunksPacket.TYPE,
                    SyncColonyChunksPacket.STREAM_CODEC,
                    (payload, ctx) -> {}
            );
        }
    }

    @SubscribeEvent
    public void onServerStarted(final ServerStartedEvent event) {
        final MinecraftServer server = event.getServer();
        loadCache(server);
        tickCounter = 0;

        for (final ServerLevel level : server.getAllLevels()) {
            final String dimId = level.dimension().location().toString();
            for (final IColony colony : IColonyManager.getInstance().getColonies(level)) {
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
        serverStarted = true;
    }

    @SubscribeEvent
    public void onServerStopping(final ServerStoppingEvent event) {
        serverStarted = false;
        if (cacheDirty) {
            saveCache(event.getServer());
        }
        KNOWN_CHUNKS.clear();
        cacheDirty = false;
        syncDirty = false;
        tickCounter = 0;
    }

    @SubscribeEvent
    public void onChunkLoad(final ChunkEvent.Load event) {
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
    public void onPlayerLogin(final PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && player.getServer() != null) {
            player.getServer().execute(() ->
                    sendSyncForLevel(player.serverLevel(), Collections.singletonList(player)));
        }
    }

    @SubscribeEvent
    public void onPlayerChangedDimension(final PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && player.getServer() != null) {
            player.getServer().execute(() ->
                    sendSyncForLevel(player.serverLevel(), Collections.singletonList(player)));
        }
    }

    @SubscribeEvent
    public void onServerTick(final ServerTickEvent.Post event) {
        if (++tickCounter < 200) return;
        tickCounter = 0;

        final MinecraftServer server = event.getServer();
        if (cacheDirty) {
            saveCache(server);
        }

        if (!syncDirty) return;
        syncDirty = false;

        for (final ServerLevel level : server.getAllLevels()) {
            final List<ServerPlayer> levelPlayers = level.players();
            if (!levelPlayers.isEmpty()) {
                sendSyncForLevel(level, levelPlayers);
            }
        }
    }

    private static boolean updateChunkCache(final String dimId, final ChunkPos pos, final int ownerId) {
        final Map<Integer, Set<ChunkPos>> byColony = KNOWN_CHUNKS.computeIfAbsent(dimId, k -> new ConcurrentHashMap<>());
        boolean changed = false;

        for (final Map.Entry<Integer, Set<ChunkPos>> entry : byColony.entrySet()) {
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

    private static void sendSyncForLevel(final ServerLevel level, final List<ServerPlayer> recipients) {
        if (recipients.isEmpty()) return;

        final String dimId = level.dimension().location().toString();
        final Map<Integer, Set<ChunkPos>> byColony = KNOWN_CHUNKS.getOrDefault(dimId, Collections.emptyMap());
        final List<IColony> colonies = IColonyManager.getInstance().getColonies(level);

        final List<SyncColonyChunksPacket.ColonyData> payload = new ArrayList<>(colonies.size());
        for (final IColony colony : colonies) {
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
        for (final ServerPlayer target : recipients) {
            PacketDistributor.sendToPlayer(target, packet);
        }
    }

    private static Path getCachePath(final MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("colonyborderfix_chunks.txt");
    }

    private static void saveCache(final MinecraftServer server) {
        try {
            final Path path = getCachePath(server);
            Files.createDirectories(path.getParent());
            final List<String> lines = new ArrayList<>();
            for (final Map.Entry<String, Map<Integer, Set<ChunkPos>>> dimEntry : KNOWN_CHUNKS.entrySet()) {
                final String dimId = dimEntry.getKey();
                for (final Map.Entry<Integer, Set<ChunkPos>> colonyEntry : dimEntry.getValue().entrySet()) {
                    for (final ChunkPos pos : colonyEntry.getValue()) {
                        lines.add(dimId + "|" + colonyEntry.getKey() + "|" + pos.x + "|" + pos.z);
                    }
                }
            }
            Files.write(path, lines);
            cacheDirty = false;
        } catch (final Exception e) {
            LOGGER.error("Failed to save ColonyBorderFix chunk cache", e);
        }
    }

    private static void loadCache(final MinecraftServer server) {
        KNOWN_CHUNKS.clear();
        cacheDirty = false;
        syncDirty = false;
        try {
            final Path path = getCachePath(server);
            if (!Files.exists(path)) return;
            final String defaultDim = Level.OVERWORLD.location().toString();

            for (final String line : Files.readAllLines(path)) {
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
        } catch (final Exception e) {
            LOGGER.error("Failed to load ColonyBorderFix chunk cache", e);
        }
    }
}
