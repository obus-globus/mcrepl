package dev.mcrepl.universal.loader;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Selects the NeoForge tick-event generation present in the target runtime. */
final class NeoForgeTickHooks {
    private static boolean installed;

    private NeoForgeTickHooks() {}

    static synchronized void install() {
        if (installed) return;
        try {
            ClassLoader loader = NeoForgeTickHooks.class.getClassLoader();
            Object handler = exists(loader, "net.neoforged.neoforge.event.tick.ServerTickEvent$Post")
                ? new NeoForgeModernTickHandler() : new NeoForge1202TickHandler();
            Class<?> neoForge = Class.forName(
                "net.neoforged.neoforge.common.NeoForge", true, loader);
            Field eventBus = neoForge.getField("EVENT_BUS");
            Object bus = eventBus.get(null);
            Method register = bus.getClass().getMethod("register", Object.class);
            register.invoke(bus, handler);
            installed = true;
            System.out.println("[mcrepl] installed NeoForge loader tick adapter="
                + handler.getClass().getSimpleName());
        } catch (Throwable failure) {
            System.err.println("[mcrepl] NeoForge loader tick adapter unavailable: "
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
}
