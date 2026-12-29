package com.example.colonyborderfix;

import com.mojang.logging.LogUtils;
import journeymap.api.v2.client.IClientAPI;
import journeymap.api.v2.client.IClientPlugin;
import journeymap.api.v2.client.JourneyMapPlugin;
import journeymap.api.v2.client.display.PolygonOverlay;
import journeymap.api.v2.client.event.MappingEvent;
import journeymap.api.v2.client.model.MapPolygonWithHoles;
import journeymap.api.v2.client.model.ShapeProperties;
import journeymap.api.v2.client.util.PolygonHelper;
import journeymap.api.v2.common.event.ClientEventRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

import java.util.List;

@JourneyMapPlugin(apiVersion = IClientAPI.API_VERSION)
public class JourneyMapColonyOverlay implements IClientPlugin {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static volatile IClientAPI jmAPI;
    private static volatile List<SyncColonyChunksPacket.ColonyData> cachedColonies = List.of();

    @Override
    public String getModId() {
        return ColonyBorderFix.MOD_ID;
    }

    @Override
    public void initialize(final IClientAPI api) {
        jmAPI = api;
        ClientEventRegistry.MAPPING_EVENT.subscribe(getModId(), this::onMappingEvent);
    }

    private void onMappingEvent(final MappingEvent event) {
        if (event.getStage() == MappingEvent.Stage.MAPPING_STARTED) {
            renderAll();
        } else if (event.getStage() == MappingEvent.Stage.MAPPING_STOPPED && jmAPI != null) {
            jmAPI.removeAll(ColonyBorderFix.MOD_ID);
        }
    }

    public static void updateColonies(final List<SyncColonyChunksPacket.ColonyData> colonies) {
        cachedColonies = colonies != null ? List.copyOf(colonies) : List.of();
        renderAll();
    }

    private static synchronized void renderAll() {
        if (jmAPI == null) {
            return;
        }

        jmAPI.removeAll(ColonyBorderFix.MOD_ID);

        for (final SyncColonyChunksPacket.ColonyData colony : cachedColonies) {
            if (colony.chunks() == null || colony.chunks().isEmpty()) {
                continue;
            }

            final ResourceLocation dimId = ResourceLocation.tryParse(colony.dimension());
            if (dimId == null) {
                continue;
            }
            final ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, dimId);

            final int rgb = colony.color() & 0xFFFFFF;
            final ShapeProperties shapeProps = new ShapeProperties()
                    .setStrokeColor(rgb)
                    .setStrokeOpacity(0.9f)
                    .setStrokeWidth(2.0f)
                    .setFillColor(rgb)
                    .setFillOpacity(0.25f);

            final List<MapPolygonWithHoles> polygons = PolygonHelper.createChunksPolygon(colony.chunks(), 64);
            for (final MapPolygonWithHoles poly : polygons) {
                final PolygonOverlay overlay = new PolygonOverlay(
                        ColonyBorderFix.MOD_ID,
                        dimension,
                        shapeProps,
                        poly
                );
                try {
                    jmAPI.show(overlay);
                } catch (final Exception e) {
                    LOGGER.warn("Failed to show JourneyMap overlay for colony {}", colony.id(), e);
                }
            }
        }
    }
}
