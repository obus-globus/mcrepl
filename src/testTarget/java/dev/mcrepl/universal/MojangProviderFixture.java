package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipFile;

/** Opt-in integration fixture for the verified official Mojang artifact provider. */
public final class MojangProviderFixture {
    private MojangProviderFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache path");
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("loader", "vanilla");
        target.put("distributionSide", "dedicated-server");
        target.put("minecraftVersion", "1.20.1");
        target.put("minecraftVersionConfidence", "authoritative");
        target.put("runtimeNamespace", "mojang-obf:1.20.1:dedicated-server");
        target.put("gameArtifacts", new ArrayList<Object>());
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("target", target);
        MojangProvider.Resolution resolution = MojangProvider.resolve(
            info, "1.20.1", new ArtifactCache(new File(arguments[0])), false, false, true);
        ZipFile named = new ZipFile(resolution.namedGameJar);
        try {
            if (named.getEntry("net/minecraft/SharedConstants.class") == null) {
                throw new AssertionError("named SharedConstants is absent");
            }
        } finally {
            named.close();
        }
        MojangProvider.Resolution offline = MojangProvider.resolve(
            info, "1.20.1", new ArtifactCache(new File(arguments[0])), true, false, false);
        if (!ArtifactCache.sha256(resolution.namedGameJar)
            .equals(ArtifactCache.sha256(offline.namedGameJar))) {
            throw new AssertionError("warm offline provider output differs");
        }
        target.put("minecraftVersionConfidence", "hook-profile");
        target.put("runtimeNamespace", null);
        expectIdentityFailure(info, arguments[0]);
        try {
            MojangProvider.resolve(info, "1.20.2", new ArtifactCache(new File(arguments[0])), true, false, false);
            throw new AssertionError("neighboring target version was accepted");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
        target.put("minecraftVersionConfidence", "authoritative");
        target.put("runtimeNamespace", "mojang-obf:1.20.1:client");
        target.put("distributionSide", "client");
        MojangProvider.Resolution client = MojangProvider.resolve(
            info, "1.20.1", new ArtifactCache(new File(arguments[0])), false, false, true);
        ZipFile clientNamed = new ZipFile(client.namedGameJar);
        try {
            if (clientNamed.getEntry("net/minecraft/client/Minecraft.class") == null
                || clientNamed.getEntry("net/minecraft/SharedConstants.class") == null) {
                throw new AssertionError("named client classes are absent");
            }
        } finally {
            clientNamed.close();
        }
        MojangProvider.Resolution clientOffline = MojangProvider.resolve(
            info, "1.20.1", new ArtifactCache(new File(arguments[0])), true, false, false);
        if (!ArtifactCache.sha256(client.namedGameJar)
            .equals(ArtifactCache.sha256(clientOffline.namedGameJar))) {
            throw new AssertionError("warm offline client provider output differs");
        }

        target.put("minecraftVersion", "1.16.5");
        target.put("runtimeNamespace", "mojang-obf:1.16.5:dedicated-server");
        target.put("distributionSide", "dedicated-server");
        MojangProvider.Resolution server1165 = MojangProvider.resolve(
            info, "1.16.5", new ArtifactCache(new File(arguments[0])), false, false, true);
        assertNamedClass(server1165, "net/minecraft/SharedConstants.class");
        MojangProvider.Resolution server1165Offline = MojangProvider.resolve(
            info, "1.16.5", new ArtifactCache(new File(arguments[0])), true, false, false);
        assertSameOutput(server1165, server1165Offline, "1.16.5 server");

        target.put("minecraftVersion", "1.17.1");
        target.put("runtimeNamespace", "mojang-obf:1.17.1:dedicated-server");
        MojangProvider.Resolution server1171 = MojangProvider.resolve(
            info, "1.17.1", new ArtifactCache(new File(arguments[0])), false, false, true);
        assertNamedClass(server1171, "net/minecraft/SharedConstants.class");
        assertNamedClass(server1171, "org/apache/logging/log4j/core/util/SystemClock.class");
        assertNamedClass(server1171,
            "META-INF/versions/9/org/apache/logging/log4j/core/util/SystemClock.class");
        MojangProvider.Resolution server1171Offline = MojangProvider.resolve(
            info, "1.17.1", new ArtifactCache(new File(arguments[0])), true, false, false);
        assertSameOutput(server1171, server1171Offline, "1.17.1 server");

        target.put("minecraftVersion", "1.14.4");
        target.put("runtimeNamespace", "mojang-obf:1.14.4:dedicated-server");
        MojangProvider.Resolution server1144 = MojangProvider.resolve(
            info, "1.14.4", new ArtifactCache(new File(arguments[0])), false, false, true);
        assertNamedClass(server1144, "net/minecraft/SharedConstants.class");
        MojangProvider.Resolution server1144Offline = MojangProvider.resolve(
            info, "1.14.4", new ArtifactCache(new File(arguments[0])), true, false, false);
        assertSameOutput(server1144, server1144Offline, "1.14.4 server");
        expectOfficialFailure(arguments[0], "1.13.2", "mappings are unavailable");
        expectOfficialFailure(arguments[0], "not-a-version", "not in Mojang manifest");
        Map<String, Object> status1144 = MojangProvider.inspectVersion(
            "1.14.4", new ArtifactCache(new File(arguments[0])), true, false);
        if (!Boolean.TRUE.equals(status1144.get("dedicatedServerResolvable"))
            || !Boolean.TRUE.equals(status1144.get("clientResolvable"))
            || !Boolean.TRUE.equals(status1144.get("dedicatedServerLiveCertified"))) {
            throw new AssertionError("wrong 1.14.4 catalog status: " + status1144);
        }
        Map<String, Object> status1132 = MojangProvider.inspectVersion(
            "1.13.2", new ArtifactCache(new File(arguments[0])), true, false);
        if (!Boolean.FALSE.equals(status1132.get("dedicatedServerResolvable"))
            || !Boolean.FALSE.equals(status1132.get("clientResolvable"))) {
            throw new AssertionError("pre-Mojmap version is cataloged as resolvable: " + status1132);
        }

        target.put("minecraftVersion", "1.21.4");
        target.put("runtimeNamespace", "mojang-obf:1.21.4:dedicated-server");
        target.put("distributionSide", "dedicated-server");
        MojangProvider.Resolution server1214 = MojangProvider.resolve(
            info, "1.21.4", new ArtifactCache(new File(arguments[0])), false, false, true);
        assertNamedClass(server1214, "net/minecraft/SharedConstants.class");
        MojangProvider.Resolution server1214Offline = MojangProvider.resolve(
            info, "1.21.4", new ArtifactCache(new File(arguments[0])), true, false, false);
        assertSameOutput(server1214, server1214Offline, "1.21.4 server");

        target.put("runtimeNamespace", "mojang-obf:1.21.4:client");
        target.put("distributionSide", "client");
        MojangProvider.Resolution client1214 = MojangProvider.resolve(
            info, "1.21.4", new ArtifactCache(new File(arguments[0])), false, false, true);
        assertNamedClass(client1214, "net/minecraft/client/Minecraft.class");
        MojangProvider.Resolution client1214Offline = MojangProvider.resolve(
            info, "1.21.4", new ArtifactCache(new File(arguments[0])), true, false, false);
        assertSameOutput(client1214, client1214Offline, "1.21.4 client");

        target.put("minecraftVersion", "26.2");
        target.put("runtimeNamespace", "mojmap");
        target.put("distributionSide", "dedicated-server");
        MojangProvider.Resolution server262 = MojangProvider.resolve(
            info, "26.2", new ArtifactCache(new File(arguments[0])), false, false, true);
        assertNamedClass(server262, "net/minecraft/SharedConstants.class");
        if (!ArtifactCache.sha256(server262.runtimeGameJar)
            .equals(ArtifactCache.sha256(server262.namedGameJar))) {
            throw new AssertionError("26.2 identity profile copied or changed the named game JAR");
        }
        MojangProvider.Resolution server262Offline = MojangProvider.resolve(
            info, "26.2", new ArtifactCache(new File(arguments[0])), true, false, false);
        assertSameOutput(server262, server262Offline, "26.2 server");

        target.put("distributionSide", "client");
        MojangProvider.Resolution client262 = MojangProvider.resolve(
            info, "26.2", new ArtifactCache(new File(arguments[0])), false, false, true);
        assertNamedClass(client262, "net/minecraft/client/Minecraft.class");
        MojangProvider.Resolution client262Offline = MojangProvider.resolve(
            info, "26.2", new ArtifactCache(new File(arguments[0])), true, false, false);
        assertSameOutput(client262, client262Offline, "26.2 client");

        System.out.println("Mojang provider fixture passed: server=" + Json.encode(resolution.report)
            + " client=" + Json.encode(client.report)
            + " server1165=" + Json.encode(server1165.report)
            + " server1171=" + Json.encode(server1171.report)
            + " server1144=" + Json.encode(server1144.report)
            + " server1214=" + Json.encode(server1214.report)
            + " client1214=" + Json.encode(client1214.report)
            + " server262=" + Json.encode(server262.report)
            + " client262=" + Json.encode(client262.report));
    }

    private static void assertNamedClass(MojangProvider.Resolution resolution, String name)
        throws Exception {
        ZipFile named = new ZipFile(resolution.namedGameJar);
        try {
            if (named.getEntry(name) == null) throw new AssertionError("named class is absent: " + name);
        } finally {
            named.close();
        }
    }

    private static void assertSameOutput(
        MojangProvider.Resolution online,
        MojangProvider.Resolution offline,
        String profile) throws Exception {
        if (!ArtifactCache.sha256(online.namedGameJar)
            .equals(ArtifactCache.sha256(offline.namedGameJar))) {
            throw new AssertionError("warm offline provider output differs for " + profile);
        }
    }

    private static void expectIdentityFailure(Map<String, Object> info, String cache) throws Exception {
        try {
            MojangProvider.resolve(info, "1.20.1", new ArtifactCache(new File(cache)), true, false, false);
            throw new AssertionError("weak target version proof was accepted without an artifact match");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static void expectOfficialFailure(String cache, String version, String message) throws Exception {
        try {
            MojangProvider.resolveOfficial(version, "dedicated-server",
                new ArtifactCache(new File(cache)), false, false, false);
            throw new AssertionError("unsupported official Mojmap version was accepted: " + version);
        } catch (IllegalArgumentException expected) {
            if (expected.getMessage() == null || !expected.getMessage().contains(message)) {
                throw new AssertionError("unexpected failure for " + version + ": " + expected, expected);
            }
        }
    }
}
