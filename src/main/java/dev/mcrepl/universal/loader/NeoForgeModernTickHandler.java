package dev.mcrepl.universal.loader;

import dev.mcrepl.universal.ModHookBridge;

/** Current NeoForge split tick-event adapter. */
public final class NeoForgeModernTickHandler {
    @net.neoforged.bus.api.SubscribeEvent
    public void server(net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) {
        ModHookBridge.drainServer();
    }

    @net.neoforged.bus.api.SubscribeEvent
    public void client(net.neoforged.neoforge.client.event.ClientTickEvent.Post event) {
        ModHookBridge.drainClient();
    }
}
