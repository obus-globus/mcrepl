package dev.mcrepl.universal.loader;

import dev.mcrepl.universal.ModHookBridge;

/** Forge 1.14+ event-bus adapter. */
public final class Forge114PlusTickHandler {
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public void server(net.minecraftforge.event.TickEvent.ServerTickEvent event) {
        ModHookBridge.drainServer();
    }

    @net.minecraftforge.eventbus.api.SubscribeEvent
    public void client(net.minecraftforge.event.TickEvent.ClientTickEvent event) {
        ModHookBridge.drainClient();
    }
}
