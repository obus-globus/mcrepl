package dev.mcrepl.universal;

import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipFile;

/** Opt-in proof against the actual 26.3 client/server artifacts, including cache upgrades. */
public final class Minecraft263Fixture {
    private Minecraft263Fixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));
        verifyStaleManifest(cache.root().toPath());
        int checked = 0;
        for (ReleaseCatalog.Target target : ReleaseCatalog.load().targets) {
            if (!"26.3".equals(target.minecraftVersion)) continue;
            MappedSourceProvider.Resolution online = MappedSourceProvider.resolve(
                target.targetInfo(), "mojmap", null, cache, false, false, false);
            MappedSourceProvider.Resolution offline = MappedSourceProvider.resolve(
                target.targetInfo(), "mojmap", null, cache, true, false, false);
            check(online.stages.isEmpty(), target.selector() + " identity needs no submission remap");
            check(online.compileClasspath.equals(offline.compileClasspath),
                target.selector() + " offline classpath");
            check(online.report.get("compileJar").equals(offline.report.get("compileJar")),
                target.selector() + " offline compile JAR");
            try (ZipFile jar = new ZipFile(String.valueOf(online.report.get("compileJar")))) {
                check(jar.getEntry("net/minecraft/server/MinecraftServer.class") != null,
                    target.selector() + " named server class");
                check(jar.getEntry("net/minecraft/util/Mth.class") != null,
                    target.selector() + " named utility class");
                if ("client".equals(target.side)) {
                    check(jar.getEntry("net/minecraft/client/Minecraft.class") != null,
                        target.selector() + " named client class");
                }
            }
            if ("fabric".equals(target.loader)) {
                try {
                    MappedSourceProvider.resolve(target.targetInfo(), "yarn", null,
                        cache, true, false, false);
                    throw new AssertionError("26.3 must not invent Yarn mappings");
                } catch (IllegalArgumentException expected) {
                    check(expected.getMessage().contains("no pinned Yarn profile"),
                        "26.3 Yarn rejection diagnostic");
                }
            }
            checked++;
            System.out.println("PASS: " + target.selector() + " online/offline");
        }
        check(checked == 8, "all four 26.3 loaders on both sides");
    }

    private static void verifyStaleManifest(Path parent) throws Exception {
        Path root = Files.createTempDirectory(parent, "stale-manifest-");
        ArtifactCache cache = new ArtifactCache(root.toFile());
        byte[] bytes = "{\"versions\":[]}".getBytes(StandardCharsets.UTF_8);
        String digest = hash(bytes);
        Files.write(root.resolve("objects").resolve(digest), bytes);
        Path refs = root.resolve("refs").resolve("mojang");
        Files.createDirectories(refs);
        Properties ref = new Properties();
        ref.setProperty("provider", "mojang");
        ref.setProperty("logicalId", "version-manifest-v2");
        ref.setProperty("url", "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
        ref.setProperty("sha256", digest);
        ref.setProperty("size", Integer.toString(bytes.length));
        try (OutputStream out = Files.newOutputStream(refs.resolve(hash(
                "mojang\nversion-manifest-v2".getBytes(StandardCharsets.UTF_8)) + ".properties"))) {
            ref.store(out, "manifest cached before 26.3 was released");
        }
        try {
            MojangProvider.inspectVersion("26.3", cache, true, false);
            throw new AssertionError("offline lookup refreshed a stale manifest");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("not in Mojang manifest"), "offline missing version");
        }
        Map<String, Object> online = MojangProvider.inspectVersion("26.3", cache, false, false);
        check("identity".equals(online.get("mappingFormat")), "26.3 named distribution");
        check(Boolean.TRUE.equals(online.get("clientResolvable")), "26.3 client metadata");
        check(Boolean.TRUE.equals(online.get("dedicatedServerResolvable")), "26.3 server metadata");
        check(online.equals(MojangProvider.inspectVersion("26.3", cache, true, false)),
            "refreshed metadata works offline");
        System.out.println("PASS: stale manifest refresh and offline reuse");
    }

    private static String hash(byte[] bytes) throws Exception {
        StringBuilder result = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            result.append(String.format("%02x", value & 0xff));
        }
        return result.toString();
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
