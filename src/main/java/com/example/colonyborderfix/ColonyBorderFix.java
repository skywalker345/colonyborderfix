package com.example.colonyborderfix;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

@Mod(ColonyBorderFix.MOD_ID)
public class ColonyBorderFix {
    public static final String MOD_ID = "colonyborderfix";

    private record RestoreTask(ChunkPos pos, int colonyId) {}

    private static final Map<ChunkPos, Integer> CHUNK_OWNER = new ConcurrentHashMap<>();
    private static final Queue<RestoreTask> RESTORE_QUEUE = new ConcurrentLinkedQueue<>();

    private int tickCounter = 0;
    private int restoreTickCounter = 0;
    private int restoreClaimed = 0;
    private int restoreSkipped = 0;
    private int restoreFailed = 0;
    private boolean restoreActive = false;
    private static boolean loggedClaimError = false;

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
    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("colonyborderfix")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("restore")
                        .executes(ctx -> startRestore(ctx.getSource())))
                .then(Commands.literal("status")
                        .executes(ctx -> showStatus(ctx.getSource())))
        );
    }

    private int startRestore(CommandSourceStack source) {
        if (CHUNK_OWNER.isEmpty()) {
            source.sendFailure(Component.literal("Кэш colonyborderfix_chunks.txt пуст — восстанавливать нечего."));
            return 0;
        }
        RESTORE_QUEUE.clear();
        for (Map.Entry<ChunkPos, Integer> entry : CHUNK_OWNER.entrySet()) {
            RESTORE_QUEUE.add(new RestoreTask(entry.getKey(), entry.getValue()));
        }
        restoreTickCounter = 0;
        restoreClaimed = 0;
        restoreSkipped = 0;
        restoreFailed = 0;
        restoreActive = true;
        loggedClaimError = false;

        int total = RESTORE_QUEUE.size();
        source.sendSuccess(() -> Component.literal(
                "[ColonyBorderFix] Запущено щадящее восстановление " + total + " чанков (2 чанка/сек)."
        ), true);
        return 1;
    }

    private int showStatus(CommandSourceStack source) {
        ServerLevel level = source.getServer().overworld();
        int total = CHUNK_OWNER.size();
        int loadedOwned = 0;
        int loadedUnclaimed = 0;
        int unloaded = 0;

        for (Map.Entry<ChunkPos, Integer> entry : CHUNK_OWNER.entrySet()) {
            ChunkPos pos = entry.getKey();
            if (!level.hasChunk(pos.x, pos.z)) {
                unloaded++;
                continue;
            }
            IColony owner = IColonyManager.getInstance().getColonyByPosFromWorld(level, pos.getWorldPosition());
            if (owner != null) {
                loadedOwned++;
            } else {
                loadedUnclaimed++;
            }
        }

        final String msg = String.format(
                "[ColonyBorderFix] В кэше: %d | Привязано: %d | НИЧЬИ: %d | Не загружено: %d | В очереди: %d",
                total, loadedOwned, loadedUnclaimed, unloaded, RESTORE_QUEUE.size()
        );
        source.sendSuccess(() -> Component.literal(msg), false);
        return 1;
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
        MinecraftServer server = event.getServer();

        if (restoreActive) {
            if (++restoreTickCounter % 10 == 0) {
                ServerLevel level = server.overworld();
                RestoreTask task = RESTORE_QUEUE.poll();
                if (task != null) {
                    IColony existing = IColonyManager.getInstance().getColonyByPosFromWorld(level, task.pos().getWorldPosition());
                    if (existing != null) {
                        restoreSkipped++;
                    } else if (claimChunkInMineColonies(level, task.colonyId(), task.pos())) {
                        restoreClaimed++;
                    } else {
                        restoreFailed++;
                    }
                }

                if (RESTORE_QUEUE.isEmpty()) {
                    restoreActive = false;
                    String summary = String.format(
                            "[ColonyBorderFix] Готово! Привязано: %d | Пропущено: %d | Ошибок: %d",
                            restoreClaimed, restoreSkipped, restoreFailed
                    );
                    server.getPlayerList().broadcastSystemMessage(Component.literal(summary), false);
                    scanAndSync(level, server.getPlayerList().getPlayers());
                }
            }
        }

        if (++tickCounter < 200) return;
        tickCounter = 0;

        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) return;

        scanAndSync(server.overworld(), players);
    }

    private static boolean claimChunkInMineColonies(ServerLevel level, int colonyId, ChunkPos pos) {
        try {
            level.getChunk(pos.x, pos.z);
            BlockPos centerPos = pos.getMiddleBlockPosition(64);

            Class<?> helperClass = Class.forName("com.minecolonies.core.util.ChunkDataHelper");
            for (Method method : helperClass.getMethods()) {
                if (!method.getName().equals("claimColonyChunks")) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 6
                        && Level.class.isAssignableFrom(params[0])
                        && params[1] == boolean.class
                        && params[2] == int.class
                        && params[3] == BlockPos.class
                        && params[4] == int.class
                        && params[5] == BlockPos.class) {
                    method.invoke(null, level, true, colonyId, centerPos, 0, BlockPos.ZERO);
                    return IColonyManager.getInstance().getColonyByPosFromWorld(level, centerPos) != null;
                }
            }
        } catch (Throwable t) {
            if (!loggedClaimError) {
                loggedClaimError = true;
                System.err.println("[ColonyBorderFix] Ошибка claimColonyChunks: " + t.getMessage());
            }
        }
        return false;
    }

    private static void scanAndSync(ServerLevel level, List<ServerPlayer> recipients) {
        List<IColony> colonies = IColonyManager.getInstance().getColonies(level);
        boolean updated = false;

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
                    CHUNK_OWNER.put(new ChunkPos(x, z), id);
                }
            }
        } catch (Exception ignored) {
        }
    }
}
