package dev.mcrepl.universal.loader;

import dev.mcrepl.universal.ModHookBridge;

/** Forge 1.7.10 FML-bus adapter. Loaded only when this exact event namespace exists. */
public final class Forge1710TickHandler {
    @cpw.mods.fml.common.eventhandler.SubscribeEvent
    public void server(cpw.mods.fml.common.gameevent.TickEvent.ServerTickEvent event) {
        ModHookBridge.drainServer();
    }

    @cpw.mods.fml.common.eventhandler.SubscribeEvent
    public void client(cpw.mods.fml.common.gameevent.TickEvent.ClientTickEvent event) {
        ModHookBridge.drainClient();
    }
}
