package dev.mcrepl.universal;

import java.lang.instrument.Instrumentation;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.Set;

final class RuntimeDetector {
    private RuntimeDetector() {}

    static Map<String, Object> detect(Instrumentation instrumentation, ClassLoader preferredLoader) {
        return detect(instrumentation, preferredLoader, true);
    }

    static Map<String, Object> detectCompact(
        Instrumentation instrumentation,
        ClassLoader preferredLoader) {
        return detect(instrumentation, preferredLoader, false);
    }

    private static Map<String, Object> detect(
        Instrumentation instrumentation,
        ClassLoader preferredLoader,
        boolean includeOrigins) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("javaVersion", System.getProperty("java.version"));
        result.put("javaFeature", Integer.valueOf(javaFeature()));
        result.put("vmName", System.getProperty("java.vm.name"));
        result.put("os", System.getProperty("os.name"));

        Detection detection = inventory(instrumentation, preferredLoader);
        ClassLoader reportedLoader = detection.gameLoader;
        if (reportedLoader == null) {
            reportedLoader = Thread.currentThread().getContextClassLoader();
            if (reportedLoader == null) reportedLoader = ClassLoader.getSystemClassLoader();
        }
        Map<String, Object> target = TargetIdentity.detect(
            instrumentation, reportedLoader, detection.loader, detection.side, includeOrigins);
        result.put("minecraft", Boolean.valueOf(detection.minecraft));
        result.put("loader", detection.loader);
        result.put("side", detection.side);
        result.put("supportLevel", detection.minecraft ? "detected" : "generic");
        result.put("gameClassLoader", loaderName(reportedLoader));
        result.put("loadedClassCount", Integer.valueOf(detection.loadedClassCount));
        result.put("ambiguousGameClassLoaders", Boolean.valueOf(detection.ambiguousGameLoaders));
        result.put("minecraftVersion", target.get("minecraftVersion"));
        result.put("runtimeNamespace", target.get("runtimeNamespace"));
        result.put("target", target);
        return result;
    }

    static ClassLoader gameLoader(Instrumentation instrumentation) {
        return gameLoader(instrumentation, null);
    }

    static ClassLoader gameLoader(Instrumentation instrumentation, ClassLoader preferredLoader) {
        Detection detection = inventory(instrumentation, preferredLoader);
        if (detection.ambiguousGameLoaders) {
            throw new IllegalStateException("multiple Minecraft class loaders are active; refusing arbitrary selection");
        }
        if (detection.gameLoader != null) return detection.gameLoader;
        if (preferredLoader != null) return preferredLoader;
        ClassLoader context = Thread.currentThread().getContextClassLoader();
        return context != null ? context : ClassLoader.getSystemClassLoader();
    }

    static int javaFeature() {
        String specification = System.getProperty("java.specification.version", "8");
        if (specification.startsWith("1.")) specification = specification.substring(2);
        int dot = specification.indexOf('.');
        if (dot >= 0) specification = specification.substring(0, dot);
        try {
            return Integer.parseInt(specification);
        } catch (NumberFormatException ignored) {
            return 8;
        }
    }

    private static Detection inventory(Instrumentation instrumentation, ClassLoader preferredLoader) {
        Detection result = new Detection();
        if (instrumentation == null) {
            probeResources(result, preferredLoader);
            return result;
        }
        Class<?>[] classes = instrumentation.getAllLoadedClasses();
        Map<ClassLoader, Boolean> gameLoaders = new IdentityHashMap<ClassLoader, Boolean>();
        Map<ClassLoader, Boolean> obfuscatedClientClasses = new IdentityHashMap<ClassLoader, Boolean>();
        Map<ClassLoader, Boolean> clientMainClasses = new IdentityHashMap<ClassLoader, Boolean>();
        Set<String> obfuscatedClientNames = new HashSet<String>();
        for (HookPlan plan : HookPlan.clientPlans()) {
            if (plan.id.contains("client-vanilla-obfuscated")) {
                obfuscatedClientNames.add(plan.targetClassName);
            }
        }
        result.loadedClassCount = classes.length;
        String fmlLoader = "none";
        boolean fabricOnFmlBridge = false;
        for (Class<?> loaded : classes) {
            String name = loaded.getName();
            if ("net.minecraft.client.Minecraft".equals(name)
                || "net.minecraft.class_310".equals(name)
                || "net.minecraft.class_1600".equals(name)) {
                result.minecraft = true;
                result.side = "client";
                gameLoaders.put(loaded.getClassLoader(), Boolean.TRUE);
            } else if ("net.minecraft.server.MinecraftServer".equals(name)) {
                result.minecraft = true;
                if ("unknown".equals(result.side)) result.side = "server";
                gameLoaders.put(loaded.getClassLoader(), Boolean.TRUE);
            }
            if (obfuscatedClientNames.contains(name)) {
                obfuscatedClientClasses.put(loaded.getClassLoader(), Boolean.TRUE);
            }
            if ("net.minecraft.client.main.Main".equals(name)) {
                clientMainClasses.put(loaded.getClassLoader(), Boolean.TRUE);
            }

            result.loader = observeLoaderClass(result.loader, name);
            fmlLoader = observeFmlLoaderClass(fmlLoader, name);
            if (isFabricOnFmlBridgeClass(name)) fabricOnFmlBridge = true;
        }
        if (fabricOnFmlBridge && !"none".equals(fmlLoader)) result.loader = fmlLoader;
        for (ClassLoader candidate : obfuscatedClientClasses.keySet()) {
            if (!clientMainClasses.containsKey(candidate)) continue;
            result.minecraft = true;
            result.side = "client";
            gameLoaders.put(candidate, Boolean.TRUE);
        }
        if (gameLoaders.size() == 1) {
            result.gameLoader = gameLoaders.keySet().iterator().next();
        } else if (gameLoaders.size() > 1) {
            if (preferredLoader != null && gameLoaders.containsKey(preferredLoader)) {
                result.gameLoader = preferredLoader;
            } else if (clientMainClasses.size() == 1
                && gameLoaders.containsKey(clientMainClasses.keySet().iterator().next())) {
                // Script/reflection mods may define analysis copies of Minecraft classes in
                // child loaders. The loader that owns the actual client launch class is stronger
                // evidence than an arbitrary duplicate MinecraftServer or Minecraft class.
                result.gameLoader = clientMainClasses.keySet().iterator().next();
            } else {
                result.ambiguousGameLoaders = true;
            }
        }
        if (has(result.gameLoader, "neoforged_logo.png")) {
            result.loader = observeLoaderResource(result.loader, "neoforged_logo.png");
        }
        String authoritativeSide = loaderSide(result.gameLoader);
        if (authoritativeSide != null) result.side = authoritativeSide;
        return result;
    }

    private static void probeResources(Detection result, ClassLoader preferredLoader) {
        ClassLoader context = preferredLoader;
        if (context == null) context = Thread.currentThread().getContextClassLoader();
        if (context == null) context = ClassLoader.getSystemClassLoader();
        result.gameLoader = context;
        if (has(context, "net/minecraft/client/Minecraft.class")) {
            result.minecraft = true;
            result.side = "client";
        } else if (has(context, "net/minecraft/server/MinecraftServer.class")) {
            result.minecraft = true;
            result.side = "server";
        }
        boolean fabricOnFmlBridge = classExists(context, "org.sinytra.connector.ConnectorUtil")
            || classExists(context, "dev.su5ed.sinytra.connector.ConnectorUtil");
        if (!fabricOnFmlBridge && (has(context, "net/fabricmc/loader/api/FabricLoader.class")
            || classExists(context, "net.fabricmc.loader.api.FabricLoader"))) {
            result.loader = "fabric";
        } else if (has(context, "neoforged_logo.png")
            || has(context, "net/neoforged/fml/loading/FMLLoader.class")
            || classExists(context, "net.neoforged.fml.loading.FMLLoader")) {
            result.loader = "neoforge";
        } else if (has(context, "cpw/mods/fml/common/Loader.class")
            || has(context, "net/minecraftforge/fml/common/Loader.class")
            || has(context, "net/minecraftforge/fml/ModList.class")
            || classExists(context, "cpw.mods.fml.common.Loader")
            || classExists(context, "net.minecraftforge.fml.common.Loader")
            || classExists(context, "net.minecraftforge.fml.ModList")
            || classExists(context, "net.minecraftforge.fml.loading.FMLEnvironment")) {
            result.loader = "forge";
        }
        String authoritativeSide = loaderSide(context);
        if (authoritativeSide != null) result.side = authoritativeSide;
    }

    private static String loaderSide(ClassLoader loader) {
        if (loader == null) return null;
        try {
            Class<?> handler = Class.forName("cpw.mods.fml.common.FMLCommonHandler", true, loader);
            Object instance = handler.getMethod("instance").invoke(null);
            Object side = handler.getMethod("getSide").invoke(instance);
            return normalizeSide(side);
        } catch (Throwable ignored) {}
        try {
            Class<?> handler = Class.forName("net.minecraftforge.fml.common.FMLCommonHandler", true, loader);
            Object instance = handler.getMethod("instance").invoke(null);
            Object side = handler.getMethod("getSide").invoke(instance);
            return normalizeSide(side);
        } catch (Throwable ignored) {}
        try {
            Class<?> environment = Class.forName("net.minecraftforge.fml.loading.FMLEnvironment", true, loader);
            Object side = environment.getField("dist").get(null);
            return normalizeSide(side);
        } catch (Throwable ignored) {}
        try {
            Class<?> environment = Class.forName("net.neoforged.fml.loading.FMLEnvironment", true, loader);
            return normalizeSide(neoForgeDist(environment));
        } catch (Throwable ignored) {}
        try {
            Class<?> fabricLoader = Class.forName("net.fabricmc.loader.api.FabricLoader", true, loader);
            Object instance = fabricLoader.getMethod("getInstance").invoke(null);
            Object side = fabricLoader.getMethod("getEnvironmentType").invoke(instance);
            return normalizeSide(side);
        } catch (Throwable ignored) {}
        return null;
    }

    /** Newer FancyModLoader releases replaced the public {@code dist} field with an accessor. */
    private static Object neoForgeDist(Class<?> environment) throws Exception {
        try {
            return environment.getMethod("getDist").invoke(null);
        } catch (NoSuchMethodException olderLoader) {
            return environment.getField("dist").get(null);
        }
    }

    private static String normalizeSide(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).toLowerCase(java.util.Locale.ROOT);
        if (text.contains("server")) return "server";
        if (text.contains("client")) return "client";
        return null;
    }

    static String observeLoaderClass(String current, String className) {
        if ("fabric".equals(current)) return current;
        if (className.startsWith("net.fabricmc.loader.")) return "fabric";
        return observeFmlLoaderClass(current, className);
    }

    static String observeFmlLoaderClass(String current, String className) {
        if (className.startsWith("net.neoforged.fml.")) return "neoforge";
        if ((className.startsWith("cpw.mods.fml.")
            || className.startsWith("net.minecraftforge.fml."))
            && !"neoforge".equals(current)) return "forge";
        return current;
    }

    /**
     * Sinytra Connector runs Fabric mods on (Neo)Forge with a bundled Fabric Loader, so
     * FabricLoader classes are present while FML still owns the game and its runtime names.
     */
    static boolean isFabricOnFmlBridgeClass(String className) {
        return className.startsWith("org.sinytra.connector.")
            || className.startsWith("dev.su5ed.sinytra.connector.");
    }

    static String observeLoaderResource(String current, String resourceName) {
        return "neoforged_logo.png".equals(resourceName) ? "neoforge" : current;
    }

    private static boolean has(ClassLoader loader, String resource) {
        return loader != null && loader.getResource(resource) != null;
    }

    private static boolean classExists(ClassLoader loader, String name) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String loaderName(ClassLoader loader) {
        return loader == null ? "bootstrap" : loader.getClass().getName() + "@"
            + Integer.toHexString(System.identityHashCode(loader));
    }

    private static final class Detection {
        boolean minecraft;
        String loader = "none";
        String side = "unknown";
        ClassLoader gameLoader;
        int loadedClassCount;
        boolean ambiguousGameLoaders;
    }
}
