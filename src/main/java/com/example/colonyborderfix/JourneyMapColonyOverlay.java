package com.example.colonyborderfix;

import com.mojang.logging.LogUtils;
import journeymap.client.api.ClientPlugin;
import journeymap.client.api.IClientAPI;
import journeymap.client.api.IClientPlugin;
import journeymap.client.api.display.PolygonOverlay;
import journeymap.client.api.event.ClientEvent;
import journeymap.client.api.model.MapPolygonWithHoles;
import journeymap.client.api.model.ShapeProperties;
import journeymap.client.api.util.PolygonHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

import java.util.*;

@ClientPlugin
public class JourneyMapColonyOverlay implements IClientPlugin {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static IClientAPI jmAPI;
    private static List<SyncColonyChunksPacket.ColonyData> cachedColonies = Collections.emptyList();

    @Override
    public void initialize(IClientAPI api) {
        jmAPI = api;
        api.subscribe(getModId(), EnumSet.of(ClientEvent.Type.MAPPING_STARTED));
    }

    @Override
    public String getModId() {
        return ColonyBorderFix.MOD_ID;
    }

    @Override
    public void onEvent(ClientEvent event) {
        if (event.type == ClientEvent.Type.MAPPING_STARTED) {
            redraw();
        }
    }

    public static void updateColonies(List<SyncColonyChunksPacket.ColonyData> colonies) {
        cachedColonies = colonies;
        redraw();
    }

    public static void redraw() {
        final Minecraft mc = Minecraft.getInstance();
        if (jmAPI == null || mc.level == null) return;

        jmAPI.removeAll(ColonyBorderFix.MOD_ID);
        final ResourceKey<Level> dimension = mc.level.dimension();
        final String currentDimId = dimension.location().toString();

        for (SyncColonyChunksPacket.ColonyData colony : cachedColonies) {
            if (colony.chunks().isEmpty() || !currentDimId.equals(colony.dimension())) continue;

            ShapeProperties shapeProps = new ShapeProperties()
                    .setStrokeColor(colony.color())
                    .setStrokeWidth(2.0f)
                    .setStrokeOpacity(0.9f)
                    .setFillColor(colony.color())
                    .setFillOpacity(0.28f);

            Set<ChunkPos> chunkSet = new HashSet<>(colony.chunks());
            List<MapPolygonWithHoles> polygons = PolygonHelper.createChunksPolygon(chunkSet, 64);
            int index = 0;
            for (MapPolygonWithHoles poly : polygons) {
                PolygonOverlay overlay = new PolygonOverlay(
                        ColonyBorderFix.MOD_ID,
                        "colony_" + colony.id() + "_" + (index++),
                        dimension,
                        shapeProps,
                        poly
                );
                overlay.setLabel(colony.name());
                try {
                    jmAPI.show(overlay);
                } catch (Exception e) {
                    LOGGER.error("Failed to display JourneyMap overlay for colony {}", colony.id(), e);
                }
            }
        }
    }
}
