package com.example.colonyborderfix;

import journeymap.api.v2.client.IClientAPI;
import journeymap.api.v2.client.IClientPlugin;
import journeymap.api.v2.client.JourneyMapPlugin;
import journeymap.api.v2.client.display.PolygonOverlay;
import journeymap.api.v2.client.model.MapPolygonWithHoles;
import journeymap.api.v2.client.model.ShapeProperties;
import journeymap.api.v2.client.util.PolygonHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.*;

@JourneyMapPlugin(apiVersion = "2.0.0")
public class JourneyMapColonyOverlay implements IClientPlugin {
    private static IClientAPI jmAPI;
    private static List<SyncColonyChunksPacket.ColonyData> cachedColonies = Collections.emptyList();

    @Override
    public void initialize(IClientAPI api) {
        jmAPI = api;
    }

    @Override
    public String getModId() {
        return ColonyBorderFix.MOD_ID;
    }

    public static void updateColonies(List<SyncColonyChunksPacket.ColonyData> colonies) {
        cachedColonies = colonies;
        redraw();
    }

    private static void redraw() {
        if (jmAPI == null) return;
        try {
            jmAPI.removeAll(ColonyBorderFix.MOD_ID);
            ResourceKey<Level> dimension = Level.OVERWORLD;

            for (SyncColonyChunksPacket.ColonyData colony : cachedColonies) {
                if (colony.chunks().isEmpty()) continue;

                Set<ChunkPos> chunkSet = new HashSet<>(colony.chunks());
                List<MapPolygonWithHoles> polygons = PolygonHelper.createChunksPolygon(chunkSet, 64);

                ShapeProperties shapeProps = new ShapeProperties()
                        .setStrokeColor(colony.color())
                        .setStrokeOpacity(0.9f)
                        .setStrokeWidth(2.5f)
                        .setFillColor(colony.color())
                        .setFillOpacity(0.22f);

                int index = 0;
                for (MapPolygonWithHoles poly : polygons) {
                    PolygonOverlay overlay = new PolygonOverlay(
                            ColonyBorderFix.MOD_ID,
                            dimension,
                            shapeProps,
                            poly
                    );
                    if (index == 0) {
                        overlay.setLabel(colony.name());
                    }
                    index++;
                    jmAPI.show(overlay);
                }
            }
        } catch (Exception ignored) {
        }
    }
}
