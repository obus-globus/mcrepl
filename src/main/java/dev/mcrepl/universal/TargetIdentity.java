package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Fail-closed target identity and typed artifact-origin evidence. */
final class TargetIdentity {
    /** Large modpacks exceed several hundred jars; matches the CLI's attached classpath limit. */
    private static final int MAX_ORIGINS = 4096;
    private static final Set<String> KNOWN_GAME_CLASSES = Collections.unmodifiableSet(
        new LinkedHashSet<String>(Arrays.asList(
            "net.minecraft.server.MinecraftServer",
            "net.minecraft.class_3176",
            "net.minecraft.client.Minecraft",
            "net.minecraft.client.MinecraftClient",
            "net.minecraft.class_310",
            "net.minecraft.class_1600",
            "enn",
            "flk")));
    private static final Pattern MINECRAFT_VERSION = Pattern.compile(
        "(?<![A-Za-z0-9])((?:1\\.)?\\d+(?:\\.\\d+){1,2})(?![A-Za-z0-9])");

    private TargetIdentity() {}

    static Map<String, Object> detect(
        Instrumentation instrumentation,
        ClassLoader gameLoader,
        String detectedLoader,
        String detectedSide,
        boolean includeOrigins) {
        Probe probe = new Probe(detectedLoader, detectedSide);
        if ("fabric".equals(detectedLoader)) probeFabric(gameLoader, probe);
        if ("forge".equals(detectedLoader)) probeForge(gameLoader, probe);
        if ("neoforge".equals(detectedLoader)) probeNeoForge(gameLoader, probe);
        probeMinecraftVersion(gameLoader, probe);
        probeRuntimeSymbols(instrumentation, gameLoader, probe);
        if (includeOrigins) probeOrigins(instrumentation, gameLoader, probe);
        probe.classifyLegacyFabric();
        return probe.toMap();
    }

    @SuppressWarnings("unchecked")
    static void addRuntimeState(
        Map<String, Object> target,
        Map<String, Object> serverHook,
        Map<String, Object> clientHook,
        boolean serverAvailable,
        boolean clientAvailable,
        boolean observedServerDrain,
        boolean observedClientDrain) {
        target.put("serverMainAvailable", Boolean.valueOf(serverAvailable || observedServerDrain));
        target.put("clientMainAvailable", Boolean.valueOf(clientAvailable || observedClientDrain));
        target.put("integratedServerRunning", Boolean.valueOf(
            "client".equals(target.get("distributionSide")) && observedServerDrain));

        List<String> namespaceEvidence = (List<String>) target.get("runtimeNamespaceEvidence");
        String serverPlan = string(serverHook.get("plan"));
        String clientPlan = string(clientHook.get("plan"));
        if (serverPlan != null) refineFromPlan(target, namespaceEvidence, serverPlan, "server hook");
        if (clientPlan != null) refineFromPlan(target, namespaceEvidence, clientPlan, "client hook");
    }

    @SuppressWarnings("unchecked")
    private static void refineFromPlan(
        Map<String, Object> target,
        List<String> namespaceEvidence,
        String plan,
        String source) {
        String version = string(target.get("minecraftVersion"));
        if (target.get("runtimeNamespace") != null) return;
        String namespace = null;
        if (plan.contains("fabric-intermediary")) {
            namespace = "intermediary";
        } else if (plan.contains("forge-official-srg")) {
            namespace = "forge-official-srg:" + unknown(version);
        } else if (plan.contains("forge-srg")) {
            namespace = "forge-srg:" + unknown(version);
        } else if (plan.contains("mojmap")) {
            namespace = "mojmap";
        } else if (plan.contains("vanilla-obfuscated") && version != null) {
            namespace = "mojang-obf:" + version + ":" + target.get("distributionSide");
        }
        if (namespace != null) {
            target.put("runtimeNamespace", namespace);
            namespaceEvidence.add(source + " selected exact symbol plan " + plan);
        }
    }

    private static void probeFabric(ClassLoader loader, Probe probe) {
        try {
            Class<?> api = named("net.fabricmc.loader.api.FabricLoader", loader);
            Object instance = invokeStatic(api, "getInstance");
            String gameVersion = fabricModVersion(api, instance, "minecraft");
            if (gameVersion != null) {
                probe.setVersion(gameVersion, "Fabric minecraft mod metadata");
            }
            probe.loaderVersion = fabricModVersion(api, instance, "fabricloader");
            if (probe.loaderVersion != null) probe.loaderEvidence.add("Fabric loader mod metadata");
            Object resolver = invoke(instance, "getMappingResolver");
            String namespace = string(invoke(resolver, "getCurrentRuntimeNamespace"));
            if (namespace != null && !namespace.isEmpty()) {
                probe.runtimeNamespaceRaw = namespace;
                if ("intermediary".equals(namespace)) probe.runtimeNamespace = "intermediary";
                else if (!"official".equals(namespace)) {
                    probe.runtimeNamespace =
                        "fabric-runtime:" + unknown(gameVersion) + ":" + namespace;
                }
                probe.runtimeNamespaceEvidence.add(
                    "Fabric MappingResolver.getCurrentRuntimeNamespace()=" + namespace);
                if ("official".equals(namespace)) {
                    probe.runtimeNamespaceEvidence.add(
                        "Fabric official namespace requires runtime symbol classification");
                }
            }
        } catch (Throwable failure) {
            probe.warnings.add("Fabric identity API unavailable: " + concise(failure));
        }
    }

    private static String fabricModVersion(Class<?> api, Object instance, String id) throws Exception {
        Object optional = api.getMethod("getModContainer", String.class).invoke(instance, id);
        Object present = invoke(optional, "isPresent");
        if (!Boolean.TRUE.equals(present)) return null;
        Object container = invoke(optional, "get");
        Object metadata = invoke(container, "getMetadata");
        Object version = invoke(metadata, "getVersion");
        Object friendly = invoke(version, "getFriendlyString");
        return string(friendly == null ? version : friendly);
    }

    private static void probeForge(ClassLoader loader, Probe probe) {
        boolean modern = false;
        try {
            Class<?> fmlLoader = named("net.minecraftforge.fml.loading.FMLLoader", loader);
            Object versionInfo = invokeStatic(fmlLoader, "versionInfo");
            String minecraft = firstString(versionInfo, "mcVersion", "minecraftVersion");
            String forge = firstString(versionInfo, "forgeVersion", "version");
            if (minecraft != null) {
                probe.setVersion(minecraft, "Forge FMLLoader.versionInfo().mcVersion()");
                modern = true;
            }
            if (forge != null) {
                probe.loaderVersion = forge;
                probe.loaderEvidence.add("Forge FMLLoader.versionInfo().forgeVersion()");
            }
        } catch (Throwable ignored) {}

        if (!modern) {
            try {
                Class<?> fmlLoader = named("net.minecraftforge.fml.loading.FMLLoader", loader);
                String minecraft = staticStringField(fmlLoader, "mcVersion");
                if (minecraft != null) {
                    probe.setVersion(minecraft, "Forge FMLLoader.mcVersion field");
                    modern = true;
                }
                if (probe.loaderVersion == null) {
                    probe.loaderVersion = staticStringField(fmlLoader, "forgeVersion");
                    if (probe.loaderVersion != null) {
                        probe.loaderEvidence.add("Forge FMLLoader.forgeVersion field");
                    }
                }
            } catch (Throwable ignored) {}
        }

        if (!modern) {
            String[] loaderNames = {"cpw.mods.fml.common.Loader", "net.minecraftforge.fml.common.Loader"};
            for (String loaderName : loaderNames) {
                try {
                    Class<?> fml = named(loaderName, loader);
                    String minecraft = staticStringField(fml, "MC_VERSION");
                    if (minecraft == null) {
                        Object instance = invokeStatic(fml, "instance");
                        minecraft = normalizeVersion(firstString(instance,
                            "getMCVersionString", "getMinecraftVersionString"));
                    }
                    if (minecraft != null) {
                        probe.setVersion(minecraft, loaderName + " Minecraft version");
                        break;
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (probe.loaderVersion == null) {
            String[] forgeVersions = {
                "net.minecraftforge.common.ForgeVersion",
                "net.minecraftforge.versions.forge.ForgeVersion"
            };
            for (String name : forgeVersions) {
                try {
                    Class<?> version = named(name, loader);
                    probe.loaderVersion = firstString(version, "getVersion");
                    if (probe.loaderVersion == null) probe.loaderVersion = staticStringField(version, "VERSION");
                    if (probe.loaderVersion != null) {
                        probe.loaderEvidence.add(name);
                        break;
                    }
                } catch (Throwable ignored) {}
            }
        }
    }

    private static void probeNeoForge(ClassLoader loader, Probe probe) {
        try {
            Class<?> fmlLoader = named("net.neoforged.fml.loading.FMLLoader", loader);
            Object versionInfo = neoForgeVersionInfo(fmlLoader);
            String minecraft = firstString(versionInfo, "mcVersion", "minecraftVersion");
            String neoforge = firstString(
                versionInfo, "neoForgeVersion", "neoforgeVersion", "forgeVersion", "version");
            if (minecraft != null) {
                probe.setVersion(minecraft, "NeoForge FMLLoader.versionInfo().mcVersion()");
            }
            if (neoforge != null) {
                probe.loaderVersion = neoforge;
                probe.loaderEvidence.add("NeoForge FMLLoader.versionInfo() loader version");
            }
        } catch (Throwable failure) {
            probe.warnings.add("NeoForge identity API unavailable: " + concise(failure));
            probeForge(loader, probe);
            if (probe.loaderVersion != null) {
                probe.loaderEvidence.add("historical NeoForge compatibility namespace");
            }
        }
    }

    /** Supports both the static API through FML 9 and the instance API introduced by FML 10. */
    static Object neoForgeVersionInfo(Class<?> fmlLoader) throws Exception {
        try {
            return invokeStatic(fmlLoader, "versionInfo");
        } catch (NoSuchMethodException absentStaticApi) {
            Object current = invokeStatic(fmlLoader, "getCurrent");
            return invoke(current, "getVersionInfo");
        }
    }

    private static void probeMinecraftVersion(ClassLoader loader, Probe probe) {
        if (probe.minecraftVersion != null) return;
        try {
            Class<?> shared = named("net.minecraft.SharedConstants", loader);
            Object current = invokeStatic(shared, "getCurrentVersion");
            String version = firstString(current, "getName", "name", "getId", "id");
            if (version != null) {
                probe.setVersion(version, "Minecraft SharedConstants current version");
                return;
            }
        } catch (Throwable ignored) {}
        try {
            Class<?> server = named("net.minecraft.server.MinecraftServer", loader);
            String version = embeddedGameVersion(server);
            if (version != null) {
                probe.setVersion(version, "Minecraft game artifact version.json");
                return;
            }
        } catch (Throwable ignored) {}
        try {
            Class<?> server = named("net.minecraft.server.MinecraftServer", loader);
            InputStream input = server.getResourceAsStream("MinecraftServer.class");
            if (input != null) {
                try {
                    String version = constantServerVersion(input);
                    if (version != null) {
                        probe.setVersion(version, "MinecraftServer constant version method");
                    }
                } finally {
                    input.close();
                }
            }
        } catch (Throwable ignored) {}
    }

    private static String embeddedGameVersion(Class<?> gameType) throws Exception {
        CodeSource source = codeSource(gameType);
        if (source == null || source.getLocation() == null
            || !"file".equalsIgnoreCase(source.getLocation().getProtocol())) return null;
        File origin = new File(source.getLocation().toURI());
        if (origin.isDirectory()) {
            File version = new File(origin, "version.json");
            if (!version.isFile()) return null;
            InputStream input = new FileInputStream(version);
            try { return versionJson(input); }
            finally { input.close(); }
        }
        JarFile jar = new JarFile(origin);
        try {
            JarEntry entry = jar.getJarEntry("version.json");
            if (entry == null || entry.getSize() > 65536L) return null;
            InputStream input = jar.getInputStream(entry);
            try { return versionJson(input); }
            finally { input.close(); }
        } finally {
            jar.close();
        }
    }

    static String versionJson(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > 65536) throw new IllegalArgumentException("version.json exceeds 64 KiB");
            output.write(buffer, 0, read);
        }
        Map<String, Object> document = Json.decodeObject(
            new String(output.toByteArray(), StandardCharsets.UTF_8));
        Set<String> candidates = new LinkedHashSet<String>();
        for (String key : Arrays.asList("id", "name", "release_target")) {
            String value = string(document.get(key));
            if (value == null) continue;
            Matcher matcher = MINECRAFT_VERSION.matcher(value.trim());
            if (matcher.matches()) candidates.add(matcher.group(1));
        }
        return candidates.size() == 1 ? candidates.iterator().next() : null;
    }

    static String constantServerVersion(InputStream input) throws Exception {
        final Set<String> candidates = new LinkedHashSet<String>();
        new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                if (!"()Ljava/lang/String;".equals(descriptor)) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitLdcInsn(Object value) {
                        if (!(value instanceof String)) return;
                        Matcher matcher = MINECRAFT_VERSION.matcher(((String) value).trim());
                        if (matcher.matches()) candidates.add(matcher.group(1));
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return candidates.size() == 1 ? candidates.iterator().next() : null;
    }

    private static void probeRuntimeSymbols(
        Instrumentation instrumentation,
        ClassLoader loader,
        Probe probe) {
        Class<?> server = loaded(instrumentation, "net.minecraft.server.MinecraftServer", loader);
        if (server == null) {
            if ("none".equals(probe.loader) && probe.minecraftVersion != null) {
                probe.setRuntimeNamespace(
                    "mojang-obf:" + probe.minecraftVersion + ":" + probe.distributionSide,
                    "Vanilla runtime has no named MinecraftServer symbols");
            }
            return;
        }
        Set<String> methods = new LinkedHashSet<String>();
        try {
            for (Method method : server.getDeclaredMethods()) methods.add(method.getName());
        } catch (Throwable failure) {
            probe.warnings.add("cannot inspect MinecraftServer runtime symbols: " + concise(failure));
            return;
        }
        String version = probe.minecraftVersion;
        if (methods.contains("method_3813") || methods.contains("method_3044")
            || methods.contains("method_20324")) {
            probe.setRuntimeNamespace("intermediary", "MinecraftServer intermediary method symbols");
        } else if (methods.contains("m_5703_")) {
            probe.setRuntimeNamespace(
                "forge-official-srg:" + unknown(version), "MinecraftServer m_ method symbols");
        } else if (methods.contains("func_71217_p")) {
            probe.setRuntimeNamespace("forge-srg:" + unknown(version), "MinecraftServer func_ method symbols");
        } else if (methods.contains("tickServer")) {
            probe.setRuntimeNamespace("mojmap", "MinecraftServer Mojmap method symbols");
        } else if ("none".equals(probe.loader) && version != null) {
            probe.setRuntimeNamespace(
                "mojang-obf:" + version + ":" + probe.distributionSide,
                "Vanilla MinecraftServer lacks named/loader runtime symbols");
        }
    }

    private static void probeOrigins(
        Instrumentation instrumentation,
        ClassLoader gameLoader,
        Probe probe) {
        LinkedHashMap<String, Map<String, Object>> compile = new LinkedHashMap<String, Map<String, Object>>();
        LinkedHashMap<String, Map<String, Object>> game = new LinkedHashMap<String, Map<String, Object>>();
        String classpath = System.getProperty("java.class.path", "");
        if (!classpath.isEmpty()) {
            for (String value : classpath.split(Pattern.quote(File.pathSeparator), -1)) {
                if (!value.isEmpty()) addOrigin(compile, fromFile(new File(value), "java.class.path"));
            }
        }
        if (instrumentation == null && gameLoader != null) {
            for (String name : KNOWN_GAME_CLASSES) {
                if (!matchesDistributionSide(name, probe.distributionSide)) continue;
                try {
                    Class<?> type = named(name, gameLoader);
                    recordKnownGameOrigin(type, name, compile, game);
                } catch (Throwable ignored) {}
            }
        }
        if (instrumentation != null) {
            Set<String> seenCodeSources = new LinkedHashSet<String>();
            for (Class<?> type : instrumentation.getAllLoadedClasses()) {
                String name = type.getName();
                if (jdkOrMcrepl(name)) continue;
                CodeSource codeSource = codeSource(type);
                boolean gameClass = KNOWN_GAME_CLASSES.contains(name);
                if (codeSource == null) {
                    if (gameClass) addOrigin(game, unavailable("class:" + name,
                        "game class has no CodeSource in " + String.valueOf(type.getClassLoader())));
                    continue;
                }
                if (gameClass) addOrigin(game, fromUrl(codeSource.getLocation(), "game class " + name));
                String codeSourceKey = normalizedIdentifier(codeSource.getLocation().toExternalForm());
                if (!seenCodeSources.add(codeSourceKey)) continue;
                Map<String, Object> origin = fromUrl(codeSource.getLocation(), "loaded class " + name);
                if (origin == null) continue;
                if (compile.size() >= MAX_ORIGINS && !compile.containsKey(originKey(origin))) {
                    // Keep scanning: later game classes still contribute game artifacts.
                    String warning = "compile origins truncated at " + MAX_ORIGINS;
                    if (!probe.warnings.contains(warning)) probe.warnings.add(warning);
                    continue;
                }
                addOrigin(compile, origin);
            }
        }
        probe.compileOrigins.addAll(compile.values());
        probe.gameArtifacts.addAll(game.values());
    }

    private static boolean matchesDistributionSide(String name, String side) {
        boolean server = "net.minecraft.server.MinecraftServer".equals(name)
            || "net.minecraft.class_3176".equals(name);
        if ("client".equals(side)) return !server;
        if ("dedicated-server".equals(side)) return server;
        return true;
    }

    private static void recordKnownGameOrigin(
        Class<?> type,
        String name,
        LinkedHashMap<String, Map<String, Object>> compile,
        LinkedHashMap<String, Map<String, Object>> game) {
        CodeSource source = codeSource(type);
        if (source == null) {
            addOrigin(game, unavailable("class:" + name,
                "game class has no CodeSource in " + String.valueOf(type.getClassLoader())));
            return;
        }
        Map<String, Object> origin = fromUrl(source.getLocation(), "game class " + name);
        addOrigin(game, origin);
        addOrigin(compile, origin);
    }

    private static CodeSource codeSource(Class<?> type) {
        try {
            if (type.getProtectionDomain() == null) return null;
            CodeSource codeSource = type.getProtectionDomain().getCodeSource();
            if (codeSource == null || codeSource.getLocation() == null) return null;
            return codeSource;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Map<String, Object> fromUrl(URL url, String evidence) {
        if ("jrt".equalsIgnoreCase(url.getProtocol())) return null;
        if ("file".equalsIgnoreCase(url.getProtocol())) {
            try {
                return fromFile(new File(url.toURI()), evidence);
            } catch (Exception ignored) {}
        }
        String protocol = url.getProtocol() == null ? "" : url.getProtocol().toLowerCase(Locale.ROOT);
        String identifier = normalizedIdentifier(url.toExternalForm());
        if ("union".equals(protocol)) {
            File backing = unionBackingJar(identifier);
            if (backing != null) return fromFile(backing, evidence);
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        String kind = "union".equals(protocol) ? "virtual"
            : "jar".equals(protocol) || identifier.contains("!/") ? "nested-jar" : "loader-container";
        result.put("kind", kind);
        result.put("identifier", identifier);
        result.put("evidence", evidence);
        result.put("materialized", Boolean.FALSE);
        return result;
    }

    /**
     * securejarhandler's union filesystem (the module layers of modern Forge and NeoForge) names
     * each jar {@code union:<encoded jar path>%23<filesystem index>!/}; that jar on disk is the
     * path-backed origin.
     */
    static File unionBackingJar(String identifier) {
        if (!identifier.startsWith("union:") || !identifier.endsWith("!/")) return null;
        String key = identifier.substring("union:".length(), identifier.length() - 2);
        int index = key.lastIndexOf("%23");
        if (index <= 0 || !key.substring(index + 3).matches("[0-9]+")) return null;
        try {
            File jar = new File(new URI("file:" + key.substring(0, index)));
            return jar.isFile() ? jar : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String normalizedIdentifier(String identifier) {
        int nestedEntry = identifier.indexOf("!/");
        return nestedEntry < 0 ? identifier : identifier.substring(0, nestedEntry + 2);
    }

    private static Map<String, Object> fromFile(File supplied, String evidence) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        File file;
        try {
            file = supplied.getCanonicalFile();
        } catch (Exception ignored) {
            file = supplied.getAbsoluteFile();
        }
        String kind = file.isDirectory() ? "directory" : file.isFile() ? "file" : "unavailable";
        result.put("kind", kind);
        result.put("identifier", file.getPath());
        result.put("path", file.getPath());
        result.put("evidence", evidence);
        result.put("materialized", Boolean.valueOf(file.exists()));
        if (file.isFile()) result.put("size", Long.valueOf(file.length()));
        return result;
    }

    private static Map<String, Object> unavailable(String identifier, String evidence) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("kind", "unavailable");
        result.put("identifier", identifier);
        result.put("evidence", evidence);
        result.put("materialized", Boolean.FALSE);
        return result;
    }

    private static void addOrigin(
        LinkedHashMap<String, Map<String, Object>> origins,
        Map<String, Object> origin) {
        if (origin == null) return;
        String key = originKey(origin);
        if (!origins.containsKey(key) && origins.size() < MAX_ORIGINS) origins.put(key, origin);
    }

    private static String originKey(Map<String, Object> origin) {
        return String.valueOf(origin.get("kind")) + ':' + origin.get("identifier");
    }

    private static boolean jdkOrMcrepl(String name) {
        return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
            || name.startsWith("sun.") || name.startsWith("com.sun.") || name.startsWith("dev.mcrepl.");
    }

    /**
     * The class as the selected game loader sees it. A loaded copy in an unrelated loader, such as a
     * mod's analysis copy, must not decide the game's runtime namespace.
     */
    private static Class<?> loaded(Instrumentation instrumentation, String name, ClassLoader loader) {
        if (instrumentation != null) {
            for (Class<?> type : instrumentation.getAllLoadedClasses()) {
                if (name.equals(type.getName()) && type.getClassLoader() == loader) return type;
            }
        }
        try {
            return Class.forName(name, false, loader);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Class<?> named(String name, ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    private static Object invokeStatic(Class<?> type, String method) throws Exception {
        return invoke(type, method);
    }

    private static Object invoke(Object target, String method) throws Exception {
        Class<?> type = target instanceof Class ? (Class<?>) target : target.getClass();
        Method selected = type.getMethod(method);
        try {
            selected.setAccessible(true);
        } catch (RuntimeException ignored) {}
        return selected.invoke(target instanceof Class ? null : target);
    }

    private static String firstString(Object target, String... methods) {
        for (String method : methods) {
            try {
                String value = string(invoke(target, method));
                if (value != null && !value.isEmpty()) return value;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    static String staticStringField(Class<?> type, String name) {
        try {
            Field field;
            try {
                field = type.getField(name);
            } catch (NoSuchFieldException notPublic) {
                field = type.getDeclaredField(name);
                try {
                    field.setAccessible(true);
                } catch (RuntimeException ignored) {}
            }
            Object value = field.get(null);
            return string(value);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String normalizeVersion(String value) {
        if (value == null) return null;
        Matcher matcher = MINECRAFT_VERSION.matcher(value);
        return matcher.find() ? matcher.group(1) : value.trim();
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String unknown(String value) {
        return value == null || value.isEmpty() ? "unknown" : value;
    }

    private static String concise(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        return current.getClass().getSimpleName() + ": " + String.valueOf(current.getMessage());
    }

    private static final class Probe {
        String loader;
        String loaderVersion;
        final List<String> loaderEvidence = new ArrayList<String>();
        String distributionSide;
        String minecraftVersion;
        String minecraftVersionConfidence = "unknown";
        final List<String> minecraftVersionEvidence = new ArrayList<String>();
        String runtimeNamespace;
        String runtimeNamespaceRaw;
        final List<String> runtimeNamespaceEvidence = new ArrayList<String>();
        final List<Map<String, Object>> gameArtifacts = new ArrayList<Map<String, Object>>();
        final List<Map<String, Object>> compileOrigins = new ArrayList<Map<String, Object>>();
        final List<String> warnings = new ArrayList<String>();

        Probe(String detectedLoader, String detectedSide) {
            this.loader = detectedLoader;
            this.distributionSide = "client".equals(detectedSide) ? "client"
                : "server".equals(detectedSide) ? "dedicated-server" : "unknown";
        }

        /** Every version source probed here is authoritative; the last successful one wins. */
        void setVersion(String version, String evidence) {
            String clean = normalizeVersion(version);
            if (clean == null || clean.isEmpty()) return;
            minecraftVersion = clean;
            minecraftVersionConfidence = "authoritative";
            minecraftVersionEvidence.add(evidence + "=" + clean);
        }

        void setRuntimeNamespace(String namespace, String evidence) {
            if (runtimeNamespace == null) runtimeNamespace = namespace;
            runtimeNamespaceEvidence.add(evidence + "=" + namespace);
        }

        void classifyLegacyFabric() {
            if (!"fabric".equals(loader)) return;
            String classpath = System.getProperty("java.class.path", "").replace('\\', '/');
            boolean marker = classpath.contains("/net/legacyfabric/intermediary/");
            boolean legacyVersion = minecraftVersion != null && minecraftVersion.startsWith("1.")
                && legacyMinor(minecraftVersion) <= 13;
            if (marker || legacyVersion) {
                loader = "legacy-fabric";
                loaderEvidence.add(marker
                    ? "net.legacyfabric intermediary artifact on target classpath"
                    : "Fabric game metadata identifies a Legacy Fabric 1.7.10-1.13.x target");
            }
        }

        Map<String, Object> toMap() {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("minecraftVersion", minecraftVersion);
            result.put("minecraftVersionConfidence", minecraftVersionConfidence);
            result.put("minecraftVersionEvidence", minecraftVersionEvidence);
            result.put("loader", "none".equals(loader) ? "vanilla" : loader);
            result.put("loaderVersion", loaderVersion);
            result.put("loaderEvidence", loaderEvidence);
            result.put("runtimeNamespace", runtimeNamespace);
            if (runtimeNamespaceRaw != null) result.put("runtimeNamespaceRaw", runtimeNamespaceRaw);
            result.put("runtimeNamespaceEvidence", runtimeNamespaceEvidence);
            result.put("distributionSide", distributionSide);
            result.put("integratedServerRunning", Boolean.FALSE);
            result.put("clientMainAvailable", Boolean.FALSE);
            result.put("serverMainAvailable", Boolean.FALSE);
            result.put("javaFeature", Integer.valueOf(RuntimeDetector.javaFeature()));
            result.put("gameArtifacts", gameArtifacts);
            result.put("compileOrigins", compileOrigins);
            if (!warnings.isEmpty()) result.put("warnings", warnings);
            return result;
        }

        private static int legacyMinor(String version) {
            String[] parts = version.split("\\.");
            if (parts.length < 2) return Integer.MAX_VALUE;
            try {
                return Integer.parseInt(parts[1]);
            } catch (NumberFormatException ignored) {
                return Integer.MAX_VALUE;
            }
        }
    }
}
