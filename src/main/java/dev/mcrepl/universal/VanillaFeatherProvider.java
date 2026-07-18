package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact old-Vanilla Feather source remapped through Calamus into Mojang obfuscation. */
final class VanillaFeatherProvider {
    private static final String ENGINE_VERSION = "vanilla-feather-asm-1";
    private static final String ORNITHE_MAVEN = "https://maven.ornithemc.net/releases/net/ornithemc/";
    private static final Map<String, Profile> PROFILES = profiles();

    private VanillaFeatherProvider() {}

    static boolean supportsVersion(String version) {
        return PROFILES.containsKey(version);
    }

    static List<Map<String, Object>> catalogProfiles() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Profile profile : PROFILES.values()) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("loader", "vanilla");
            row.put("loaderVersion", null);
            row.put("provider", "vanilla-feather");
            row.put("minecraftVersion", profile.version);
            row.put("sourceNamespace", "feather");
            row.put("runtimeNamespace", "mojang-obf:" + profile.version + ":<side>");
            row.put("mappingPipeline", "feather->calamus->mojang-obf");
            row.put("mappingVersion", profile.featherVersion);
            row.put("mappingFormat", "tiny-v1+tiny-v2");
            row.put("dedicatedServerLiveCertified", Boolean.FALSE);
            row.put("clientProviderCertified", Boolean.FALSE);
            result.add(row);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    static MappedSourceProvider.Resolution resolve(
        Map<String, Object> targetInfo,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        final boolean verbose) throws Exception {
        Object rawTarget = targetInfo.get("target");
        if (!(rawTarget instanceof Map)) {
            throw new IllegalArgumentException("target identity is absent or invalid");
        }
        Map<String, Object> target = (Map<String, Object>) rawTarget;
        if (!"vanilla".equals(string(target.get("loader")))) {
            throw new IllegalArgumentException("the Vanilla Feather provider requires a Vanilla target");
        }
        final String side = string(target.get("distributionSide"));
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException(
                "the Vanilla Feather provider requires a client or dedicated-server distribution; detected side="
                    + side);
        }
        String detectedVersion = string(target.get("minecraftVersion"));
        final String version = requestedVersion == null ? detectedVersion : requestedVersion;
        if (version == null || version.isEmpty()) {
            throw new IllegalArgumentException(
                "the target did not expose a Minecraft version; pass --minecraft=<exact-version>");
        }
        if (detectedVersion != null && !detectedVersion.equals(version)) {
            throw new IllegalArgumentException(
                "requested Minecraft " + version + " but target reports " + detectedVersion);
        }
        final Profile profile = PROFILES.get(version);
        if (profile == null) {
            throw new IllegalArgumentException(
                "the Vanilla Feather provider has no exact profile for " + version);
        }
        final String expectedRuntime = MojangProvider.runtimeNamespace(version, side);
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        if (runtimeNamespace != null && !expectedRuntime.equals(runtimeNamespace)) {
            throw new IllegalArgumentException(
                "Vanilla " + version + " provider expected runtime namespace " + expectedRuntime
                    + "; detected " + runtimeNamespace);
        }

        final MojangProvider.Distribution official = MojangProvider.resolveDistribution(
            version, side, cache, offline, refresh);
        final String gameSha256 = ArtifactCache.sha256(official.gameJar);
        String identityProof = MojangProvider.verifyTargetArtifact(
            target, version, side, official.distribution.sha256, gameSha256);

        final ArtifactCache.Resolved calamusArtifact = cache.fetch(
            "vanilla-feather", "calamus/" + version,
            new URL(ORNITHE_MAVEN + "calamus-intermediary-gen2/" + version
                + "/calamus-intermediary-gen2-" + version + ".jar"),
            "SHA-256", profile.calamusSha256, ArtifactCache.MAX_METADATA_BYTES,
            offline, refresh);
        final NameMappings calamusMappings = NameMappings.parseTinyV1(
            MappingArtifacts.readTiny(calamusArtifact.file, "Ornithe Calamus"));
        if (calamusMappings.classCount() == 0 || calamusMappings.methodCount() == 0) {
            throw new IOException("Ornithe Calamus mappings are empty for " + version);
        }

        final ArtifactCache.Resolved featherArtifact = cache.fetch(
            "vanilla-feather", "feather/" + profile.featherVersion + "/v2",
            new URL(ORNITHE_MAVEN + "feather-gen2/" + profile.featherVersion
                + "/feather-gen2-" + profile.featherVersion + "-v2.jar"),
            "SHA-256", profile.featherSha256, ArtifactCache.MAX_METADATA_BYTES,
            offline, refresh);
        final NameMappings featherMappings = NameMappings.parseTinyV2(
            MappingArtifacts.readTiny(featherArtifact.file, "Ornithe Feather"),
            "intermediary", "named");
        if (featherMappings.classCount() == 0 || featherMappings.methodCount() == 0) {
            throw new IOException("Ornithe Feather mappings are empty for " + version);
        }

        String intermediaryKey = ENGINE_VERSION + "\nintermediary\n" + version + '\n' + side + '\n'
            + gameSha256 + '\n' + calamusArtifact.sha256;
        final File intermediaryJar = cache.prepared(
            intermediaryKey, new ArtifactCache.PreparedBuilder() {
                @Override
                public void build(File output) throws Exception {
                    if (verbose) {
                        System.err.println("[mcrepl] generating Vanilla " + version + ' ' + side
                            + " Calamus intermediate JAR");
                    }
                    MojangProvider.remapJar(
                        official.gameJar,
                        output,
                        calamusMappings.namedToObfuscated(
                            ClassHierarchy.fromJar(official.gameJar)));
                }
            });
        final String intermediarySha256 = ArtifactCache.sha256(intermediaryJar);

        String featherKey = ENGINE_VERSION + "\nfeather\n" + version + '\n' + side + '\n'
            + intermediarySha256 + '\n' + featherArtifact.sha256;
        final File compileJar = cache.prepared(featherKey, new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                if (verbose) {
                    System.err.println("[mcrepl] generating Vanilla " + version + ' ' + side
                        + " Feather compile JAR");
                }
                MojangProvider.remapJar(
                    intermediaryJar,
                    output,
                    featherMappings.namedToObfuscated(
                        ClassHierarchy.fromJar(intermediaryJar)));
            }
        });

        List<File> compileClasspath = new ArrayList<File>();
        compileClasspath.add(compileJar);
        compileClasspath.addAll(official.libraries);
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        stages.add(new MappedSourceProvider.Stage(
            "feather-to-calamus", compileJar, featherMappings.inverted()));
        stages.add(new MappedSourceProvider.Stage(
            "calamus-to-mojang-obfuscated", intermediaryJar, calamusMappings.inverted()));

        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "vanilla-feather");
        report.put("sourceNamespace", "feather");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("runtimeNamespace", expectedRuntime);
        report.put("identityProof", identityProof);
        report.put("mappingPipeline", "feather->calamus->mojang-obf");
        report.put("mappingFormat", "tiny-v1+tiny-v2");
        report.put("mappingVersion", profile.featherVersion);
        report.put("manifestSha256", official.manifest.sha256);
        report.put("versionMetadataSha256", official.versionMetadata.sha256);
        report.put("distributionArtifactSha256", official.distribution.sha256);
        report.put("gameJarSha256", gameSha256);
        report.put("calamusCoordinate", "net.ornithemc:calamus-intermediary-gen2:" + version);
        report.put("calamusArtifactSha256", calamusArtifact.sha256);
        report.put("calamusClasses", Integer.valueOf(calamusMappings.classCount()));
        report.put("calamusFields", Integer.valueOf(calamusMappings.fieldCount()));
        report.put("calamusMethods", Integer.valueOf(calamusMappings.methodCount()));
        report.put("featherCoordinate", "net.ornithemc:feather-gen2:"
            + profile.featherVersion + ":v2");
        report.put("featherArtifactSha256", featherArtifact.sha256);
        report.put("featherClasses", Integer.valueOf(featherMappings.classCount()));
        report.put("featherFields", Integer.valueOf(featherMappings.fieldCount()));
        report.put("featherMethods", Integer.valueOf(featherMappings.methodCount()));
        report.put("compileInput", "verified-mojang-distribution-unpatched");
        report.put("intermediaryJar", intermediaryJar.getCanonicalPath());
        report.put("intermediaryJarSha256", intermediarySha256);
        report.put("compileJar", compileJar.getCanonicalPath());
        report.put("compileJarSha256", ArtifactCache.sha256(compileJar));
        report.put("libraryCount", Integer.valueOf(official.libraries.size()));
        return new MappedSourceProvider.Resolution(compileClasspath, stages, report);
    }

    private static Map<String, Profile> profiles() {
        Map<String, Profile> profiles = new LinkedHashMap<String, Profile>();
        add(profiles, "1.8.1",
            "d89e75f7d4833533d47e6ba573082ceb5e3b368f290caf24ad68a032511dab69",
            "3ee68a0daabfc114b8455a9666d3535d12d127eaaeb309f39e1a80d48ca2ae68");
        add(profiles, "1.8.2",
            "fd196285d2718e98e17e4fdcb42580b8633405b37014e5e80488413e19bb6896",
            "411e0d55cc0869970bb2ccb75280a06ccd84fe0df655787093feeb59f9e56a22");
        add(profiles, "1.8.3",
            "94f7ac16e76d7919c3acd1cdf38270ed5f9b58af96b9acafac12bcc21ae5542d",
            "8dea1376b14cc296ae7ca0cc4de9bfa9db7806b13335edc84fa7eed0f534c44a");
        add(profiles, "1.8.4",
            "5600fc0aece76a7d2b8aa5c854bb701f1db97e692acc7a55cd964b7ebb7feae2",
            "8f21b6641d50519094e3c3a139437c6207a6ea36cbb803ce8bee37b039458906");
        add(profiles, "1.8.5",
            "8ae46f9083d79784ae10ee3b2333690f46cc5fc6ef5776fcafc9e0122619e0c1",
            "82b5550cd54e3e23a5b05f7214390c005c3f06694aa78d0b205e397ee539efc4");
        add(profiles, "1.8.6",
            "fcf924ee06fff76fa005c564deb413f587dca8cc8e580d9750f160a04cf5798f",
            "78912250cd4b548ebffd9661a013427bcb6a34a404604703d053ced1bb554a1f");
        add(profiles, "1.8.7",
            "d37c34039471a94551736eb4d9b257e87c1ef59628433a2e047ec370dc7cba3d",
            "f90a4f604b8935ec2eb315a8ee391d87279f419ce14389752ff015549fed84d6");
        add(profiles, "1.9.1",
            "7851a57197d3e03936a5346799683e1c8feb53888da2a9a428cc5fc099e4ef3d",
            "01249a825fe953902d0d45dd690ea51cb06c6cac2505c68389d11bdd88915f49");
        add(profiles, "1.9.3",
            "6f3ac23f04c9a389c1dfb9055536714e1de54b827ce20d7b6cf3c237f2a405e7",
            "e5a8770d11f7481fca1b805b837cd43dbb228b1ea5d5a4e007f5800d07e82d93");
        add(profiles, "1.10",
            "547d85e68f4f5a6dab806bfce4f08b98fdc208cb856868b554ffc1162418abf6",
            "8c8d317c5c85dac2c22033635229bac3da7680c0f20ac354e906b81bc118b9b4");
        add(profiles, "1.10.1",
            "fe1b2fed0ee86581d5fd116e193d6271e72253633ee75696094783ff9e5de922",
            "e819bbcf33f3258ef1ee86010118c1ed2313a1eac779548614a2ce5ce99c26f4");
        return profiles;
    }

    private static void add(
        Map<String, Profile> profiles,
        String version,
        String calamusSha256,
        String featherSha256) {
        Profile profile = new Profile(
            version, version + "+build.1", calamusSha256, featherSha256);
        if (profiles.put(version, profile) != null) {
            throw new AssertionError("duplicate Vanilla Feather profile " + version);
        }
    }

    private static final class Profile {
        final String version;
        final String featherVersion;
        final String calamusSha256;
        final String featherSha256;

        Profile(
            String version,
            String featherVersion,
            String calamusSha256,
            String featherSha256) {
            this.version = version;
            this.featherVersion = featherVersion;
            this.calamusSha256 = calamusSha256;
            this.featherSha256 = featherSha256;
        }
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
