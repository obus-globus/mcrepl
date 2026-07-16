package dev.mcrepl.universal.loader;

import dev.mcrepl.universal.ModHookBridge;

/** Forge 1.8 through 1.12 FML-bus adapter. */
public final class Forge18To112TickHandler {
    @net.minecraftforge.fml.common.eventhandler.SubscribeEvent
    public void server(net.minecraftforge.fml.common.gameevent.TickEvent.ServerTickEvent event) {
        ModHookBridge.drainServer();
    }

    @net.minecraftforge.fml.common.eventhandler.SubscribeEvent
    public void client(net.minecraftforge.fml.common.gameevent.TickEvent.ClientTickEvent event) {
        ModHookBridge.drainClient();
    }
}
