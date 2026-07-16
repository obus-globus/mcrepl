package dev.mcrepl.universal.loader;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Selects the smallest loader-native tick adapter for Forge mod-only activation. */
final class ForgeTickHooks {
    private static boolean installed;

    private ForgeTickHooks() {}

    static synchronized void install() {
        if (installed) return;
        try {
            ClassLoader loader = ForgeTickHooks.class.getClassLoader();
            Object handler;
            Object bus;
            if (exists(loader, "cpw.mods.fml.common.FMLCommonHandler")) {
                handler = new Forge1710TickHandler();
                bus = fmlBus(loader, "cpw.mods.fml.common.FMLCommonHandler");
            } else if (exists(loader, "net.minecraftforge.fml.common.eventhandler.SubscribeEvent")) {
                handler = new Forge18To112TickHandler();
                bus = fmlBus(loader, "net.minecraftforge.fml.common.FMLCommonHandler");
            } else if (exists(loader, "net.minecraftforge.fml.common.gameevent.TickEvent$ServerTickEvent")) {
                handler = new Forge113TickHandler();
                bus = forgeBus(loader);
            } else {
                handler = new Forge114PlusTickHandler();
                bus = forgeBus(loader);
            }
            Method register = bus.getClass().getMethod("register", Object.class);
            register.invoke(bus, handler);
            installed = true;
            System.out.println("[mcrepl] installed Forge loader tick adapter="
                + handler.getClass().getSimpleName());
        } catch (Throwable failure) {
            System.err.println("[mcrepl] Forge loader tick adapter unavailable: "
                + failure.getClass().getName() + ": " + String.valueOf(failure.getMessage()));
        }
    }

    private static boolean exists(ClassLoader loader, String name) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (ClassNotFoundException absent) {
            return false;
        }
    }

    private static Object fmlBus(ClassLoader loader, String handlerName) throws Exception {
        Class<?> type = Class.forName(handlerName, true, loader);
        Object handler = type.getMethod("instance").invoke(null);
        return type.getMethod("bus").invoke(handler);
    }

    private static Object forgeBus(ClassLoader loader) throws Exception {
        Class<?> type = Class.forName("net.minecraftforge.common.MinecraftForge", true, loader);
        Field field = type.getField("EVENT_BUS");
        return field.get(null);
    }
}
