package dev.mcrepl.universal;

import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipFile;

/**
 * Opt-in proof against one named release's actual client/server artifacts, including cache
 * upgrades. Checks every catalogued loader; without a release argument it takes the newest one.
 */
public final class ReleaseArtifactsFixture {
    private ReleaseArtifactsFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length < 1 || arguments.length > 2) {
            throw new IllegalArgumentException("expected cache directory and optional release");
        }
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));
        List<ReleaseCatalog.Target> targets = ReleaseCatalog.load().targets;
        String release = arguments.length == 2 ? arguments[1]
            : targets.get(targets.size() - 1).minecraftVersion;
        verifyStaleManifest(cache.root().toPath(), release);
        int checked = 0;
        for (ReleaseCatalog.Target target : targets) {
            if (!release.equals(target.minecraftVersion)) continue;
            check("mojmap".equals(target.runtimeNamespace), target.selector() + " is a named release");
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
                    throw new AssertionError(release + " must not invent Yarn mappings");
                } catch (IllegalArgumentException expected) {
                    check(expected.getMessage().contains("no pinned Yarn profile"),
                        release + " Yarn rejection diagnostic");
                }
            }
            checked++;
            System.out.println("PASS: " + target.selector() + " online/offline");
        }
        check(checked > 0, release + " is in the release catalog");
        System.out.println("PASS: Minecraft " + release + " artifacts for " + checked + " targets");
    }

    private static void verifyStaleManifest(Path parent, String release) throws Exception {
        Path root = Files.createTempDirectory(parent, "stale-manifest-");
        ArtifactCache cache = new ArtifactCache(root.toFile());
        byte[] bytes = "{\"versions\":[]}".getBytes(StandardCharsets.UTF_8);
        String digest = Digests.sha256(bytes);
        Files.write(root.resolve("objects").resolve(digest), bytes);
        Path refs = root.resolve("refs").resolve("mojang");
        Files.createDirectories(refs);
        Properties ref = new Properties();
        ref.setProperty("provider", "mojang");
        ref.setProperty("logicalId", "version-manifest-v2");
        ref.setProperty("url", "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json");
        ref.setProperty("sha256", digest);
        ref.setProperty("size", Integer.toString(bytes.length));
        try (OutputStream out = Files.newOutputStream(refs.resolve(Digests.sha256(
                "mojang\nversion-manifest-v2".getBytes(StandardCharsets.UTF_8)) + ".properties"))) {
            ref.store(out, "manifest cached before " + release + " was released");
        }
        try {
            MojangProvider.inspectVersion(release, cache, true, false);
            throw new AssertionError("offline lookup refreshed a stale manifest");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("not in Mojang manifest"), "offline missing version");
        }
        Map<String, Object> online = MojangProvider.inspectVersion(release, cache, false, false);
        check("identity".equals(online.get("mappingFormat")), release + " named distribution");
        check(Boolean.TRUE.equals(online.get("clientResolvable")), release + " client metadata");
        check(Boolean.TRUE.equals(online.get("dedicatedServerResolvable")), release + " server metadata");
        check(online.equals(MojangProvider.inspectVersion(release, cache, true, false)),
            "refreshed metadata works offline");
        System.out.println("PASS: stale manifest refresh and offline reuse");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
