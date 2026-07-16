package dev.mcrepl.universal.loader;

import dev.mcrepl.universal.ModHookBridge;

/** Forge 1.13 event-bus adapter. */
public final class Forge113TickHandler {
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public void server(net.minecraftforge.fml.common.gameevent.TickEvent.ServerTickEvent event) {
        ModHookBridge.drainServer();
    }

    @net.minecraftforge.eventbus.api.SubscribeEvent
    public void client(net.minecraftforge.fml.common.gameevent.TickEvent.ClientTickEvent event) {
        ModHookBridge.drainClient();
    }
}
