package com.example.colonyborderfix;

import net.neoforged.neoforge.network.handling.IPayloadContext;

public final class ClientPayloadHandler {
    private ClientPayloadHandler() {
    }

    public static void handle(final SyncColonyChunksPacket msg, final IPayloadContext ctx) {
        ctx.enqueueWork(() -> JourneyMapColonyOverlay.updateColonies(msg.colonies()));
    }
}
