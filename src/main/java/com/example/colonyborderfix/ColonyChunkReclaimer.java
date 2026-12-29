package com.example.colonyborderfix;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.claim.IChunkClaimData;
import com.minecolonies.api.util.ColonyUtils;
import com.minecolonies.core.colony.Colony;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import static com.minecolonies.api.util.constant.ColonyManagerConstants.NO_COLONY_ID;

/**
 * Перенос механизма закрепления и восстановления чанков из MineColonies 1.21.1
 * (ChunkDataHelper + ChunkClaimData) с защитой от потери владельца.
 */
public final class ColonyChunkReclaimer {
    private static final int DEFAULT_INITIAL_COLONY_SIZE = 4;

    private ColonyChunkReclaimer() {
    }

    /**
     * Проверяет и восстанавливает привязку чанка при его загрузке.
     * Не стирает неизвестный owningColony в NBT без явного запроса.
     *
     * @return ID актуальной колонии-владельца или NO_COLONY_ID.
     */
    public static int repairAndLoadChunk(final LevelChunk chunk, final ServerLevel level) {
        final ChunkPos chunkPos = chunk.getPos();
        final long chunkKey = ChunkPos.asLong(chunkPos.x, chunkPos.z);
        final ResourceKey<Level> dimension = level.dimension();

        final IChunkClaimData claimData = IColonyManager.getInstance().getClaimData(dimension, chunkPos);
        if (claimData == null) {
            return NO_COLONY_ID;
        }

        final int owningId = claimData.getOwningColony();
        final IColony currentOwner = owningId != NO_COLONY_ID
                ? IColonyManager.getInstance().getColonyByDimension(owningId, dimension)
                : null;

        if (currentOwner != null) {
            // Устраняем рассинхрон между IChunkClaimData и данными самого LevelChunk
            if (ColonyUtils.getOwningColony(chunk) != owningId) {
                claimData.setOwningColony(owningId, chunk);
                chunk.setUnsaved(true);
            }
            currentOwner.addLoadedChunk(chunkKey, chunk);
            return owningId;
        }

        // Владелец пуст или колония удалена — восстанавливаем по зданиям, затем по статическим клеймам
        final IColony recovered = findValidColonyFromClaims(claimData, dimension);
        if (recovered != null) {
            claimData.setOwningColony(recovered.getID(), chunk);
            recovered.addLoadedChunk(chunkKey, chunk);
            chunk.setUnsaved(true);
            return recovered.getID();
        }

        return NO_COLONY_ID;
    }

    /**
     * Возвращает ID живой колонии-владельца чанка из реестра клеймов.
     */
    public static int getValidOwnerId(final ServerLevel level, final ChunkPos chunkPos) {
        final IChunkClaimData claimData = IColonyManager.getInstance().getClaimData(level.dimension(), chunkPos);
        if (claimData == null) {
            return NO_COLONY_ID;
        }
        final int ownerId = claimData.getOwningColony();
        if (ownerId == NO_COLONY_ID) {
            return NO_COLONY_ID;
        }
        return IColonyManager.getInstance().getColonyByDimension(ownerId, level.dimension()) != null
                ? ownerId
                : NO_COLONY_ID;
    }

    /**
     * Закрепляет чанк за колонией (аналог ChunkDataHelper.tryClaim).
     */
    public static boolean claimChunk(
            final ServerLevel level,
            final LevelChunk chunk,
            final IColony iColony,
            final boolean forceOwnerChange
    ) {
        final ResourceKey<Level> dimension = level.dimension();
        final ChunkPos chunkPos = chunk.getPos();
        final long chunkKey = ChunkPos.asLong(chunkPos.x, chunkPos.z);

        IChunkClaimData claimData = IColonyManager.getInstance().getClaimData(dimension, chunkPos);
        if (claimData == null) {
            if (!(iColony instanceof Colony colony)) {
                return false;
            }
            claimData = colony.claimNewChunk(chunkPos);
            if (claimData == null) {
                return false;
            }
        }

        final int targetId = iColony.getID();
        claimData.addColony(targetId, chunk);

        final int currentOwnerId = claimData.getOwningColony();
        final IColony currentOwner = currentOwnerId != NO_COLONY_ID
                ? IColonyManager.getInstance().getColonyByDimension(currentOwnerId, dimension)
                : null;

        if (forceOwnerChange || currentOwnerId == NO_COLONY_ID || currentOwner == null) {
            if (currentOwner != null && currentOwnerId != targetId) {
                currentOwner.removeLoadedChunk(chunkKey);
            }
            claimData.setOwningColony(targetId, chunk);
            iColony.addLoadedChunk(chunkKey, chunk);
        } else if (currentOwnerId == targetId) {
            if (ColonyUtils.getOwningColony(chunk) != targetId) {
                claimData.setOwningColony(targetId, chunk);
            }
            iColony.addLoadedChunk(chunkKey, chunk);
        }

        chunk.setUnsaved(true);
        return true;
    }

    /**
     * Гарантирует закрепление стартового радиуса колонии (аналог claimColonyChunks + staticClaimInRange).
     */
    public static int ensureInitialColonyTerritory(
            final ServerLevel level,
            final IColony colony,
            final boolean forceOwnerChange,
            final boolean loadMissingChunks,
            final BiConsumer<ChunkPos, Integer> onResolved
    ) {
        final int range = getInitialColonySize();
        if (range <= 0) {
            return 0;
        }

        final ChunkPos center = new ChunkPos(colony.getCenter());
        int claimed = 0;

        for (int x = center.x - range; x <= center.x + range; x++) {
            for (int z = center.z - range; z <= center.z + range; z++) {
                if (!loadMissingChunks && !level.hasChunk(x, z)) {
                    continue;
                }
                final LevelChunk chunk = level.getChunk(x, z);
                if (claimChunk(level, chunk, colony, forceOwnerChange)) {
                    claimed++;
                }
                if (onResolved != null) {
                    onResolved.accept(chunk.getPos(), getValidOwnerId(level, chunk.getPos()));
                }
            }
        }
        return claimed;
    }

    private static IColony findValidColonyFromClaims(
            final IChunkClaimData claimData,
            final ResourceKey<Level> dimension
    ) {
        // Сначала динамические клеймы от существующих зданий
        final Map<Integer, Set<BlockPos>> buildings = claimData.getAllClaimingBuildings();
        if (buildings != null) {
            for (final Map.Entry<Integer, Set<BlockPos>> entry : buildings.entrySet()) {
                final IColony candidate = IColonyManager.getInstance().getColonyByDimension(entry.getKey(), dimension);
                if (candidate == null || entry.getValue() == null) {
                    continue;
                }
                for (final BlockPos buildingPos : entry.getValue()) {
                    if (candidate.getCommonBuildingManager().getBuilding(buildingPos) != null) {
                        return candidate;
                    }
                }
            }
        }

        // Затем статические клеймы колонии
        final List<Integer> staticClaims = claimData.getStaticClaimColonies();
        if (staticClaims != null) {
            for (final int colonyId : staticClaims) {
                final IColony candidate = IColonyManager.getInstance().getColonyByDimension(colonyId, dimension);
                if (candidate != null) {
                    return candidate;
                }
            }
        }

        return null;
    }

    // Хелпер для чтения initialColonySize без прямой зависимости от com.ldtteam.common.config.Configurations
    private static int getInitialColonySize() {
        try {
            final Class<?> mineColoniesClass = Class.forName("com.minecolonies.core.MineColonies");
            final Object config = mineColoniesClass.getMethod("getConfig").invoke(null);
            if (config == null) {
                return DEFAULT_INITIAL_COLONY_SIZE;
            }
            final Object serverConfig = config.getClass().getMethod("getServer").invoke(config);
            if (serverConfig == null) {
                return DEFAULT_INITIAL_COLONY_SIZE;
            }
            final Object sizeValue = serverConfig.getClass().getField("initialColonySize").get(serverConfig);
            if (sizeValue == null) {
                return DEFAULT_INITIAL_COLONY_SIZE;
            }
            final Object result = sizeValue.getClass().getMethod("get").invoke(sizeValue);
            if (result instanceof Number num) {
                return num.intValue();
            }
        } catch (final ReflectiveOperationException | RuntimeException ignored) {
            // Если структура конфига отличается — используем резервное значение
        }
        return DEFAULT_INITIAL_COLONY_SIZE;
    }
}
