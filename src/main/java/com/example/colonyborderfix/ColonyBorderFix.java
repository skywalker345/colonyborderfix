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
            if (!level.hasChunk(pos
