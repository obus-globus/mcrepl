package dev.mcrepl.universal.loader;

import dev.mcrepl.universal.ModHookBridge;

/** NeoForge 1.20.2-1.20.4 event adapter. */
public final class NeoForge1202TickHandler {
    @net.neoforged.bus.api.SubscribeEvent
    public void server(net.neoforged.neoforge.event.TickEvent.ServerTickEvent event) {
        ModHookBridge.drainServer();
    }

    @net.neoforged.bus.api.SubscribeEvent
    public void client(net.neoforged.neoforge.event.TickEvent.ClientTickEvent event) {
        ModHookBridge.drainClient();
    }
}
