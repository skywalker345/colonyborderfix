package com.example.colonyborderfix;

import journeymap.api.v2.client.IClientAPI;
import journeymap.api.v2.client.IClientPlugin;
import journeymap.api.v2.client.JourneyMapPlugin;
import journeymap.api.v2.client.display.PolygonOverlay;
import journeymap.api.v2.client.model.MapPolygonWithHoles;
import journeymap.api.v2.client.model.ShapeProperties;
import journeymap.api.v2.client.util.PolygonHelper;
import journeymap.api.v2.common.event.ClientEvent;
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

    private static void redraw() {
        if (jmAPI == null) return;
        try {
            jmAPI.removeAll(ColonyBorderFix.MOD_ID);
            ResourceKey<Level> dimension = Level.OVERWORLD;

            for (SyncColonyChunksPacket.ColonyData colony : cachedColonies) {
                if (colony.chunks().isEmpty()) continue;

                Set<ChunkPos> chunkSet = new HashSet<>(colony.chunks());
                List<MapPolygonWithHoles> polygons = PolygonHelper.createChunksPolygon(chunkSet, 64);

                MapPolygonWithHoles mainPoly = null;
                int maxPoints = -1;
                for (MapPolygonWithHoles poly : polygons) {
                    int pts = poly.getHull().getPoints().size();
                    if (pts > maxPoints) {
                        maxPoints = pts;
                        mainPoly = poly;
                    }
                }

                ShapeProperties shapeProps = new ShapeProperties()
                        .setStrokeColor(colony.color())
                        .setStrokeOpacity(0.9f)
                        .setStrokeWidth(2.5f)
                        .setFillColor(colony.color())
                        .setFillOpacity(0.22f);

                int index = 0;
                for (MapPolygonWithHoles poly : polygons) {
                    String overlayId = "colony_" + colony.id() + "_" + (index++);
                    PolygonOverlay overlay = new PolygonOverlay(
                            ColonyBorderFix.MOD_ID,
                            overlayId,
                            dimension,
                            shapeProps,
                            poly
                    );
                    if (poly == mainPoly) {
                        overlay.setLabel(colony.name());
                    }
                    jmAPI.show(overlay);
                }
            }
        } catch (Exception ignored) {
        }
    }
}
