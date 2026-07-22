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

    /** Portable Feather source names ending in Mojang's official obfuscated namespace. */
    static MappedSourceProvider.Resolution resolvePortable(
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("loader", "vanilla");
        target.put("distributionSide", side);
        target.put("minecraftVersion", version);
        target.put("minecraftVersionConfidence", "authoritative");
        target.put("runtimeNamespace", MojangProvider.runtimeNamespace(version, side));
        target.put("gameArtifacts", new ArrayList<Object>());
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("target", target);
        return resolve(info, version, cache, offline, refresh, verbose);
    }

    private static Map<String, Profile> profiles() {
        Map<String, Profile> profiles = new LinkedHashMap<String, Profile>();
        add(profiles, "1.7.10",
            "cac86511af679f2f6530e5f37b1e86fae4754dc05fdbf4b859a640037d5ef5e7",
            "b2b1c4cb9b93aa4315bc3f953b0bfac1ee8d710af2879d5e66d0c94bbc758331");
        add(profiles, "1.8",
            "d016365c937ab1620e9d42aaa6404302110d18417e03f1636986e1b37b01db43",
            "b26332c83e3172ab467ea3d4f996dc7cb23a81243a5a8cd8ff5b2e24e56cb55c");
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
        add(profiles, "1.8.8",
            "d9c612b23b980403ec9dc0f1648437d5eb094dbcf2d2b126c924228a2fed9899",
            "da7bfb23ffe9528e7ac72a3f53399833813d5e38780cfc0977949cd56d749c52");
        add(profiles, "1.8.9",
            "470806c5774277215528e8c0597212498f335907b7678d76b7f6f22a8e007bab",
            "71ef6bbc93cecc8e38479b9e954cbb0d16866a0643505b5ad2a45e2a4064fff1");
        add(profiles, "1.9",
            "9feb31a228271505509a8931dbe1b66f344303e47ae645de916873684b92228e",
            "7cdf23421480acc181c4b2c1523ed0aa2c8e7155b3bdf73b251c03e524d81cde");
        add(profiles, "1.9.1",
            "7851a57197d3e03936a5346799683e1c8feb53888da2a9a428cc5fc099e4ef3d",
            "01249a825fe953902d0d45dd690ea51cb06c6cac2505c68389d11bdd88915f49");
        add(profiles, "1.9.2",
            "f000507984153c2b658bea321fbe33a6b02724d74be497f99cac91b169c4f021",
            "739d0b43df28fbd7bdb2d5f6274ba9a85aa90bedc0abc35dae88b0beef99f48f");
        add(profiles, "1.9.3",
            "6f3ac23f04c9a389c1dfb9055536714e1de54b827ce20d7b6cf3c237f2a405e7",
            "e5a8770d11f7481fca1b805b837cd43dbb228b1ea5d5a4e007f5800d07e82d93");
        add(profiles, "1.9.4",
            "176c0cb2c49cfcb63e49e3450803c76cfe09cd9fa794f3e2b4cf815d3345a86f",
            "f815a17683eed6153f28be8d3014d7cad66a08d97d104d34dd67ca4f7a054ebc");
        add(profiles, "1.10",
            "547d85e68f4f5a6dab806bfce4f08b98fdc208cb856868b554ffc1162418abf6",
            "8c8d317c5c85dac2c22033635229bac3da7680c0f20ac354e906b81bc118b9b4");
        add(profiles, "1.10.1",
            "fe1b2fed0ee86581d5fd116e193d6271e72253633ee75696094783ff9e5de922",
            "e819bbcf33f3258ef1ee86010118c1ed2313a1eac779548614a2ce5ce99c26f4");
        add(profiles, "1.10.2",
            "76d8bc7500359dce07d6cb9b99fb02d03ca257a53eaf37540b0711c4a561515d",
            "e3c69c0ffbeb96d93cb4dbdccf30407291cfc4125bdba598d22522ea8b5a38af");
        add(profiles, "1.11",
            "9515a2493814a1a07fd9e4b5ceaff3320e7fa10fef0110dc6ed08461579f9f5a",
            "e6b12c5752cc89f40807b8136caa5022decfc248dc7a5da82ace2d5de03d6394");
        add(profiles, "1.11.1",
            "c7e37ce2f2064e905c7a51c898384eb5efd3898671822a476e9748127dd0ce0a",
            "6e4e8c01bc73292af6e4da80afabc8fb33f3ec0ae60e621a32eff1ceb81a0d76");
        add(profiles, "1.11.2",
            "c6710ce3ddd0b6abeae305082cbb5edf0f5a4c9a03845569a085be50a8e3a5e5",
            "d22afdfab76c4122587e3bf9612a1d46a1c9671b6f3a090be773c9cdff62b1b5");
        add(profiles, "1.12",
            "1c05445245cff3428b07ed67be00a51813064a45d3b9d259c6a8d284e31e8927",
            "d572c19e3f95667bd5ec2a8b009392f71fd13ff9c76c07087aa260eb2c21d02a");
        add(profiles, "1.12.1",
            "f110fb2e675170d41285c6cc52944c50de10570b12e5b33784798154198514f2",
            "8966d55a0e8386e1f4b6bc6c2f9e0b5aad473ec59e10befde8d63aafabb7901e");
        add(profiles, "1.12.2",
            "d1e34ea5d52212c2574fa0a607c74336e67ef00977ef30dbf1c14d360fea02fe",
            "cbab485361ab86281db819aaa0e38429a7782ec4e8bdfaedcd5a567818cccf2c");
        add(profiles, "1.13",
            "2cf034961d96dafd7bebaef2c32e678d73366a7c26241afb06df7bb7d6c910ff",
            "af40301036380ae4d7e5d7986e12a25b174debee8aa6d9a7b89f96ffcc1f3afa");
        add(profiles, "1.13.1",
            "89e9b34ec83edfc429a823ff0028057d3bacb33db4fb99e5f72c30cbcd4f2684",
            "5bc31d7d67ec8bccfa7a27bfe937f5cc3ec3c5500c8b26a786b6a17c6fe39290");
        add(profiles, "1.13.2",
            "cca164efc3e7184ac6b365e80cbdfcae4581a59a66dd3c8fea8cb0d0656c6ba3",
            "1fa31d17cf906a8a4d03a224dd5c6e0e3d5e06b4eaa2abffb8a121ca937e0ae2");
        add(profiles, "1.14",
            "be744684ec6dabc2390554773b52e8d5d64f935b04545f4b18f50cf1bce1959a",
            "035ab025b9bb20d164e5cf2b3c450d8c4d69008b2db5abeb19bd7be16de57f9d");
        add(profiles, "1.14.1",
            "6ac0330131f7496ace4006a4f97442789b3766b0b38c88bfe4442c80a635f5bd",
            "ce60b53cbf21ee91724f3352d0de951c392759bd3a15c8dc69c593984411745a");
        add(profiles, "1.14.2",
            "2a9cd38156d3c42c748cea3e119d652c5e08bd26bb2b1d3f4e3633b9c7531931",
            "1eed6569f919e8499369ec67aa88503fceb27009ce61c76d8da8b8b2beb426af");
        add(profiles, "1.14.3",
            "633c329b14876719c7d12920b89f650219580263b1d1a686ca672d64595f7232",
            "638636a18b6ce08feba608b0c3deeebf90ba3655b16dfa81cb5ab2c6cdcc7747");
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
