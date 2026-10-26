package dev.mcrepl.universal;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Plain-JVM regression for hook-profile identity and dynamic client/integrated state. */
public final class TargetIdentityFixture {
    private TargetIdentityFixture() {}

    public static void main(String[] arguments) {
        Map<String, Object> legacy = target("dedicated-server");
        Map<String, Object> serverHook = new LinkedHashMap<String, Object>();
        serverHook.put("plan", "server-vanilla-obfuscated-1.7.10-run-to-u-v1");
        TargetIdentity.addRuntimeState(
            legacy, serverHook, new LinkedHashMap<String, Object>(), true, false, false, false);
        if (legacy.get("minecraftVersion") != null
            || legacy.get("runtimeNamespace") != null
            || !Boolean.TRUE.equals(legacy.get("serverMainAvailable"))) {
            throw new AssertionError("anchor-named hook claimed exact identity: " + legacy);
        }

        Map<String, Object> ambiguous = target("dedicated-server");
        Map<String, Object> ambiguousHook = new LinkedHashMap<String, Object>();
        ambiguousHook.put("plan", "server-vanilla-obfuscated-run-to-a-booleansupplier-v1");
        TargetIdentity.addRuntimeState(
            ambiguous, ambiguousHook, new LinkedHashMap<String, Object>(), true, false, false, false);
        if (ambiguous.get("minecraftVersion") != null
            || ambiguous.get("runtimeNamespace") != null
            || !Boolean.TRUE.equals(ambiguous.get("serverMainAvailable"))) {
            throw new AssertionError("shared hook shape claimed an exact version: " + ambiguous);
        }

        Map<String, Object> client = target("client");
        client.put("minecraftVersion", "26.2");
        client.put("minecraftVersionConfidence", "authoritative");
        client.put("runtimeNamespace", "mojmap");
        TargetIdentity.addRuntimeState(
            client,
            new LinkedHashMap<String, Object>(),
            new LinkedHashMap<String, Object>(),
            false,
            false,
            true,
            true);
        if (!Boolean.TRUE.equals(client.get("integratedServerRunning"))
            || !Boolean.TRUE.equals(client.get("serverMainAvailable"))
            || !Boolean.TRUE.equals(client.get("clientMainAvailable"))
            || !"client".equals(client.get("distributionSide"))) {
            throw new AssertionError("dynamic integrated state failed: " + client);
        }
        try {
            if (!(TargetIdentity.neoForgeVersionInfo(StaticNeoLoader.class)
                    instanceof FakeNeoVersionInfo)) {
                throw new AssertionError("static NeoForge version API failed");
            }
            if (!(TargetIdentity.neoForgeVersionInfo(InstanceNeoLoader.class)
                    instanceof FakeNeoVersionInfo)) {
                throw new AssertionError("instance NeoForge version API failed");
            }
        } catch (Exception failure) {
            throw new AssertionError("NeoForge version API boundary failed", failure);
        }
        if (!"1.16.5".equals(TargetIdentity.staticStringField(
                LegacyForgeFields.class, "mcVersion"))
            || !"36.2.34".equals(TargetIdentity.staticStringField(
                LegacyForgeFields.class, "forgeVersion"))) {
            throw new AssertionError("package-private legacy Forge version fields were not readable");
        }
        try {
            String embedded = TargetIdentity.versionJson(new ByteArrayInputStream(
                ("{\"id\":\"1.21.11\",\"name\":\"1.21.11\",\"stable\":true}")
                    .getBytes(StandardCharsets.UTF_8)));
            if (!"1.21.11".equals(embedded)) {
                throw new AssertionError("embedded game version was not decoded: " + embedded);
            }
            String earlyEmbedded = TargetIdentity.versionJson(new ByteArrayInputStream(
                ("{\"id\":\"1.14.2 / build-hash\",\"name\":\"1.14.2\","
                    + "\"release_target\":\"1.14.2\"}").getBytes(StandardCharsets.UTF_8)));
            if (!"1.14.2".equals(earlyEmbedded)) {
                throw new AssertionError(
                    "early embedded game version was not decoded: " + earlyEmbedded);
            }
        } catch (Exception failure) {
            throw new AssertionError("embedded game version boundary failed", failure);
        }
        try {
            java.io.InputStream bytecode = LegacyServerVersion.class.getResourceAsStream(
                "TargetIdentityFixture$LegacyServerVersion.class");
            if (bytecode == null) throw new AssertionError("legacy fixture bytecode is absent");
            String constant;
            try { constant = TargetIdentity.constantServerVersion(bytecode); }
            finally { bytecode.close(); }
            if (!"1.13.2".equals(constant)) {
                throw new AssertionError("constant server version was not decoded: " + constant);
            }
        } catch (Exception failure) {
            throw new AssertionError("constant server version boundary failed", failure);
        }
        verifyUnionBackingJar();
        System.out.println("PASS: target identity hook profile and dynamic lanes");
    }

    private static void verifyUnionBackingJar() {
        try {
            java.nio.file.Path directory = java.nio.file.Files.createTempDirectory("mcrepl union #fixture");
            java.io.File jar = directory.resolve("mod a.jar").toFile();
            try {
                java.nio.file.Files.write(jar.toPath(), new byte[0]);
                String key = "union:" + jar.toURI().getRawPath();
                java.io.File resolved = TargetIdentity.unionBackingJar(key + "%2342!/");
                if (resolved == null || !resolved.getCanonicalFile().equals(jar.getCanonicalFile())) {
                    throw new AssertionError("union jar was not resolved to its backing file: " + resolved);
                }
                if (TargetIdentity.unionBackingJar(key + "!/") != null
                    || TargetIdentity.unionBackingJar(key.replace("mod%20a", "absent") + "%231!/") != null) {
                    throw new AssertionError("malformed or absent union jar was resolved");
                }
            } finally {
                jar.delete();
                directory.toFile().delete();
            }
        } catch (java.io.IOException failure) {
            throw new AssertionError("union jar fixture failed", failure);
        }
    }

    public static final class FakeNeoVersionInfo {}

    public static final class StaticNeoLoader {
        public static FakeNeoVersionInfo versionInfo() { return new FakeNeoVersionInfo(); }
    }

    public static final class InstanceNeoLoader {
        public static InstanceNeoLoader getCurrent() { return new InstanceNeoLoader(); }
        public FakeNeoVersionInfo getVersionInfo() { return new FakeNeoVersionInfo(); }
    }

    private static final class LegacyForgeFields {
        static String mcVersion = "1.16.5";
        static String forgeVersion = "36.2.34";
    }

    public static final class LegacyServerVersion {
        public String x() { return "1.13.2"; }
    }

    private static Map<String, Object> target(String distributionSide) {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", null);
        target.put("minecraftVersionConfidence", "unknown");
        target.put("minecraftVersionEvidence", new ArrayList<String>());
        target.put("runtimeNamespace", null);
        target.put("runtimeNamespaceEvidence", new ArrayList<String>());
        target.put("distributionSide", distributionSide);
        target.put("integratedServerRunning", Boolean.FALSE);
        target.put("serverMainAvailable", Boolean.FALSE);
        target.put("clientMainAvailable", Boolean.FALSE);
        return target;
    }
}
