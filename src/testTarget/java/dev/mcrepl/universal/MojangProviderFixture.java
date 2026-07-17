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
            throw new AssertionError("unsupported provider version was accepted");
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
        System.out.println("Mojang provider fixture passed: server=" + Json.encode(resolution.report)
            + " client=" + Json.encode(client.report));
    }

    private static void expectIdentityFailure(Map<String, Object> info, String cache) throws Exception {
        try {
            MojangProvider.resolve(info, "1.20.1", new ArtifactCache(new File(cache)), true, false, false);
            throw new AssertionError("weak target version proof was accepted without an artifact match");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }
}
