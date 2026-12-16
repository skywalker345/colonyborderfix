package com.example.colonyborderfix;

import journeymap.client.api.model.MapPolygonWithHoles;
import journeymap.client.api.ClientPlugin;
import journeymap.client.api.IClientAPI;
import journeymap.client.api.IClientPlugin;
import journeymap.client.api.display.PolygonOverlay;
import journeymap.client.api.event.ClientEvent;
import journeymap.client.api.model.MapPolygon;
import journeymap.client.api.model.ShapeProperties;
import journeymap.client.api.util.PolygonHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.*;

@ClientPlugin
public class JourneyMapColonyOverlay implements IClientPlugin {
    private static IClientAPI jmAPI;
    private static List<SyncColonyChunksPacket.ColonyData> cachedColonies = Collections.emptyList();

    @Override
    public void initialize(IClientAPI api) {
        jmAPI = api;
        // Подписываемся на событие загрузки карты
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
        if (jmAPI == null || Minecraft.getInstance().level == null) return;

        jmAPI.removeAll(ColonyBorderFix.MOD_ID);
        ResourceKey<Level> dimension = Minecraft.getInstance().level.dimension();

        for (SyncColonyChunksPacket.ColonyData colony : cachedColonies) {
            if (colony.chunks().isEmpty()) continue;

            ShapeProperties shapeProps = new ShapeProperties()
                    .setStrokeColor(colony.color())
                    .setStrokeWidth(2.0f)
                    .setStrokeOpacity(0.9f)
                    .setFillColor(colony.color())
                    .setFillOpacity(0.28f);

            // PolygonHelper объединяет смежные чанки в цельные полигоны без внутренних разрывов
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
                    e.printStackTrace();
                }
            }
        }
    }
}
