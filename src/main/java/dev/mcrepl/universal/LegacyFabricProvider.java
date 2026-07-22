package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact Legacy Fabric Intermediary/Yarn provider; loader APIs stay opt-in. */
final class LegacyFabricProvider {
    private static final String ENGINE_VERSION = "legacy-fabric-yarn-asm-1";
    private static final Map<String, Profile> PROFILES = profiles();

    private LegacyFabricProvider() {}

    static List<Map<String, Object>> catalogProfiles() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, Profile> entry : PROFILES.entrySet()) {
            result.add(catalogProfile(entry.getKey(), "0.19.3", entry.getValue()));
        }
        return result;
    }

    private static Map<String, Object> catalogProfile(
        String version,
        String certifiedLoaderVersion,
        Profile profile) {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("loader", "legacy-fabric");
        row.put("minecraftVersion", version);
        row.put("certifiedLoaderVersion", certifiedLoaderVersion);
        row.put("sourceNamespace", "yarn");
        row.put("runtimeNamespace", "intermediary");
        row.put("mappingVersion", profile.yarnVersion);
        row.put("dedicatedServerLiveCertified", Boolean.TRUE);
        row.put("clientLiveCertified", Boolean.FALSE);
        return row;
    }

    static MappedSourceProvider.Resolution resolve(
        Map<String, Object> targetInfo,
        String sourceNamespace,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        final boolean verbose) throws Exception {
        Map<String, Object> target = object(targetInfo.get("target"), "target identity");
        if (!"legacy-fabric".equals(string(target.get("loader")))) {
            throw new IllegalArgumentException(
                "the Legacy Fabric provider requires a Legacy Fabric target");
        }
        String side = string(target.get("distributionSide"));
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException(
                "the Legacy Fabric provider requires a client or dedicated-server distribution; detected side="
                    + side);
        }
        String detectedVersion = string(target.get("minecraftVersion"));
        String version = requestedVersion == null ? detectedVersion : requestedVersion;
        if (version == null || version.isEmpty()) {
            throw new IllegalArgumentException(
                "the target did not expose a Minecraft version; pass --minecraft=<exact-version>");
        }
        if (detectedVersion != null && !detectedVersion.equals(version)) {
            throw new IllegalArgumentException(
                "requested Minecraft " + version + " but target reports " + detectedVersion);
        }
        if (!"authoritative".equals(string(target.get("minecraftVersionConfidence")))) {
            throw new IllegalArgumentException(
                "Legacy Fabric mapped source requires an authoritative target Minecraft version");
        }
        String loaderVersion = string(target.get("loaderVersion"));
        if (loaderVersion == null || loaderVersion.isEmpty()) {
            throw new IllegalArgumentException("Legacy Fabric Loader version evidence is absent");
        }
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        String rawNamespace = string(target.get("runtimeNamespaceRaw"));
        if (rawNamespace == null) rawNamespace = runtimeNamespace;
        if (!"intermediary".equals(runtimeNamespace) || !"intermediary".equals(rawNamespace)) {
            throw new IllegalArgumentException(
                "Legacy Fabric provider expected runtime namespace intermediary; detected "
                    + runtimeNamespace + " (raw=" + rawNamespace + ')');
        }
        if (!"yarn".equals(sourceNamespace)) {
            throw new IllegalArgumentException(
                "Legacy Fabric source namespace is not implemented: " + sourceNamespace
                    + "; use --source-namespace=yarn");
        }

        final Profile profile = Profile.forVersion(version);
        final ArtifactCache.Resolved intermediaryArtifact = cache.fetch(
            "legacy-fabric",
            "intermediary/" + version,
            new URL("https://maven.legacyfabric.net/net/legacyfabric/intermediary/" + version
                + "/intermediary-" + version + ".jar"),
            "SHA-256",
            profile.intermediarySha256,
            ArtifactCache.MAX_METADATA_BYTES,
            offline,
            refresh);
        final NameMappings intermediaryMappings = NameMappings.parseTinyV1(
            MappingArtifacts.readTiny(intermediaryArtifact.file, "Legacy Fabric Intermediary"));
        if (intermediaryMappings.classCount() == 0 || intermediaryMappings.methodCount() == 0) {
            throw new IOException("Legacy Fabric Intermediary mappings are empty for " + version);
        }

        final ArtifactCache.Resolved yarnArtifact = cache.fetch(
            "legacy-fabric",
            "yarn/" + profile.yarnVersion + "/v2",
            new URL("https://maven.legacyfabric.net/net/legacyfabric/yarn/" + profile.yarnVersion
                + "/yarn-" + profile.yarnVersion + "-v2.jar"),
            "SHA-256",
            profile.yarnSha256,
            ArtifactCache.MAX_METADATA_BYTES,
            offline,
            refresh);
        final NameMappings yarnMappings = NameMappings.parseTinyV2(
            MappingArtifacts.readTiny(yarnArtifact.file, "Legacy Yarn"),
            "intermediary",
            "named");
        if (yarnMappings.classCount() == 0 || yarnMappings.methodCount() == 0) {
            throw new IOException("Legacy Yarn mappings are empty for " + version);
        }

        final File targetIntermediaryGameJar = MappingArtifacts.materializedGameArtifact(
            target, "Legacy Fabric");
        final MojangProvider.Distribution official = targetIntermediaryGameJar == null
            ? MojangProvider.resolveDistribution(version, side, cache, offline, refresh)
            : null;
        final File compileInput = targetIntermediaryGameJar == null
            ? official.gameJar : targetIntermediaryGameJar;
        final String compileInputKind = targetIntermediaryGameJar == null
            ? "generated-official-to-intermediary" : "authenticated-target-intermediary";
        final String compileInputSha256 = ArtifactCache.sha256(compileInput);
        String preparedKey = ENGINE_VERSION + '\n' + version + '\n' + side + '\n'
            + compileInputKind + '\n' + compileInputSha256 + '\n'
            + intermediaryArtifact.sha256 + '\n' + yarnArtifact.sha256;
        final File yarnGameJar = cache.prepared(preparedKey, new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                if (verbose) {
                    System.err.println("[mcrepl] generating Legacy Yarn " + side
                        + " compile JAR for " + version + " using " + profile.yarnVersion);
                }
                if (targetIntermediaryGameJar != null) {
                    MojangProvider.remapJar(
                        targetIntermediaryGameJar,
                        output,
                        yarnMappings.namedToObfuscated(
                            ClassHierarchy.fromJar(targetIntermediaryGameJar)));
                } else {
                    File intermediaryJar = File.createTempFile(
                        "mcrepl-legacy-intermediary-", ".jar", output.getParentFile());
                    try {
                        MojangProvider.remapJar(
                            official.gameJar,
                            intermediaryJar,
                            intermediaryMappings.namedToObfuscated(
                                ClassHierarchy.fromJar(official.gameJar)));
                        MojangProvider.remapJar(
                            intermediaryJar,
                            output,
                            yarnMappings.namedToObfuscated(
                                ClassHierarchy.fromJar(intermediaryJar)));
                    } finally {
                        Files.deleteIfExists(intermediaryJar.toPath());
                    }
                }
            }
        });

        List<File> compileClasspath = new ArrayList<File>();
        compileClasspath.add(yarnGameJar);
        if (official != null) compileClasspath.addAll(official.libraries);
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        stages.add(new MappedSourceProvider.Stage(
            "legacy-yarn-to-intermediary", yarnGameJar, yarnMappings.inverted()));

        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "legacy-fabric");
        report.put("sourceNamespace", "yarn");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", runtimeNamespace);
        report.put("runtimeNamespaceRaw", rawNamespace);
        report.put("identityProof", "authoritative-legacy-fabric-metadata-and-runtime-namespace");
        report.put("mappingPipeline", "legacy-yarn->intermediary");
        report.put("mappingVersion", profile.yarnVersion);
        if (official != null) {
            report.put("manifestSha256", official.manifest.sha256);
            report.put("versionMetadataSha256", official.versionMetadata.sha256);
            report.put("distributionArtifactSha256", official.distribution.sha256);
            report.put("gameJarSha256", ArtifactCache.sha256(official.gameJar));
        }
        report.put("intermediaryArtifactSha256", intermediaryArtifact.sha256);
        report.put("intermediaryClasses", Integer.valueOf(intermediaryMappings.classCount()));
        report.put("intermediaryFields", Integer.valueOf(intermediaryMappings.fieldCount()));
        report.put("intermediaryMethods", Integer.valueOf(intermediaryMappings.methodCount()));
        report.put("yarnArtifactSha256", yarnArtifact.sha256);
        report.put("yarnClasses", Integer.valueOf(yarnMappings.classCount()));
        report.put("yarnFields", Integer.valueOf(yarnMappings.fieldCount()));
        report.put("yarnMethods", Integer.valueOf(yarnMappings.methodCount()));
        report.put("yarnCompileInput", compileInputKind);
        report.put("yarnCompileInputSha256", compileInputSha256);
        report.put("compileJar", yarnGameJar.getCanonicalPath());
        report.put("compileJarSha256", ArtifactCache.sha256(yarnGameJar));
        return new MappedSourceProvider.Resolution(compileClasspath, stages, report);
    }

    /** Exact Legacy Fabric official/intermediary edge for cross-loader source namespaces. */
    static MappedSourceProvider.IntermediaryBridge intermediaryBridge(
        final String version,
        final String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        final boolean verbose) throws Exception {
        Profile profile = Profile.forVersion(version);
        final ArtifactCache.Resolved artifact = cache.fetch(
            "legacy-fabric", "intermediary/" + version,
            new URL("https://maven.legacyfabric.net/net/legacyfabric/intermediary/" + version
                + "/intermediary-" + version + ".jar"),
            "SHA-256", profile.intermediarySha256,
            ArtifactCache.MAX_METADATA_BYTES, offline, refresh);
        final NameMappings mappings = NameMappings.parseTinyV1(
            MappingArtifacts.readTiny(artifact.file, "Legacy Fabric Intermediary"));
        if (mappings.classCount() == 0 || mappings.methodCount() == 0) {
            throw new IOException("Legacy Fabric Intermediary mappings are empty for " + version);
        }
        final MojangProvider.Distribution distribution = MojangProvider.resolveDistribution(
            version, side, cache, offline, refresh);
        String key = ENGINE_VERSION + "\nportable-intermediary\n" + version + '\n' + side + '\n'
            + ArtifactCache.sha256(distribution.gameJar) + '\n' + artifact.sha256;
        File intermediaryJar = cache.prepared(key, new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                if (verbose) {
                    System.err.println("[mcrepl] generating portable Legacy Fabric intermediary "
                        + side + " JAR for " + version);
                }
                MojangProvider.remapJar(
                    distribution.gameJar, output,
                    mappings.namedToObfuscated(ClassHierarchy.fromJar(distribution.gameJar)));
            }
        });
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("edge", "official->intermediary");
        report.put("provider", "legacy-fabric");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("artifactSha256", artifact.sha256);
        report.put("officialJarSha256", ArtifactCache.sha256(distribution.gameJar));
        report.put("intermediaryJarSha256", ArtifactCache.sha256(intermediaryJar));
        return new MappedSourceProvider.IntermediaryBridge(
            distribution.gameJar, intermediaryJar, mappings, report);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String label) {
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException(label + " is absent or invalid");
        }
        return (Map<String, Object>) value;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static final class Profile {
        final String yarnVersion;
        final String intermediarySha256;
        final String yarnSha256;

        Profile(String yarnVersion, String intermediarySha256, String yarnSha256) {
            this.yarnVersion = yarnVersion;
            this.intermediarySha256 = intermediarySha256;
            this.yarnSha256 = yarnSha256;
        }

        static Profile forVersion(String version) {
            Profile profile = PROFILES.get(version);
            if (profile != null) return profile;
            throw new IllegalArgumentException(
                "the Legacy Fabric Yarn provider has no profile for " + version
                    + "; supported versions: " + PROFILES.keySet());
        }
    }

    private static Map<String, Profile> profiles() {
        Map<String, Profile> profiles = new LinkedHashMap<String, Profile>();
        add(profiles, "1.7.10", "1.7.10+build.603",
            "ba6908f7b7bb627dfe26d6f6263befbb46b9d0fea18fbd3678e8bce21f099171",
            "2a1c17bdd5d88ebdc0c14bc806db2d9071d2261322871f8f0f28e54cf6e3ae9b");
        add(profiles, "1.8", "1.8+build.604",
            "c5d4d7f57fede92d8344aa62949e7d9e873e7435767684cd7033c90d8bcfccff",
            "bd19c5a477b1a08a85be07db5588d177be57c31e0ee1729a5126ba9a546811fc");
        add(profiles, "1.8.1", "1.8.1+build.604",
            "b18843082dd094afa86698d4c5499084706a783694bacb7cabb1dad492bfe58e",
            "e4e6126952a0d22225ea952905bad969b1ed4462c9ab5bb1b528ecb2de845a01");
        add(profiles, "1.8.2", "1.8.2+build.604",
            "4a5f8730131ebbe587449f201f45d486043b7fe6c8f02f399187f9eccf7e256f",
            "81430c9ffdbea0ac82d74d2a2b49f9e7abcf2119d5843059f221a8ab3a708175");
        add(profiles, "1.8.3", "1.8.3+build.604",
            "4a5f8730131ebbe587449f201f45d486043b7fe6c8f02f399187f9eccf7e256f",
            "9926ef41c7451923cd6e069fc3f78d08136e668d125d1d08df6a52e7f35255c2");
        add(profiles, "1.8.4", "1.8.4+build.604",
            "49665354bc0f278659a8615ce1e7433e5cc7af9fec078b225370b57ef0a52bf7",
            "5249de0dd550b6841f89f5162c8150f85d0ebcd73974deda3cb0a44cc4e8ef05");
        add(profiles, "1.8.5", "1.8.5+build.604",
            "acdf9fe7bb4a4b7e8a26fb06f04f626cbeeb3f0464e7f951ad00b537ff9ee7c7",
            "c24db874a5c77996a04a3b630ea4781dbeb92d16e2646e3faf62e77bd594ff9c");
        add(profiles, "1.8.6", "1.8.6+build.603",
            "400061a022e9f09e4730518c36db2a75b8d5e25781deb11f58817a5a6eb6d11f",
            "76137b387f05d50a0322dbc73ff452e3f3379226824906f34190bc7240bb0b04");
        add(profiles, "1.8.7", "1.8.7+build.604",
            "dbe0b7bdbedc7b59914b089afd8117218ad4e23f6373acf9d1a1b27869494cb0",
            "dc07ccdfcbf895947af63f92ef6ea0edde756a2880557372b0f008fe942d4bad");
        add(profiles, "1.8.8", "1.8.8+build.604",
            "7ca5e303877caff0eecf8303ea0aad8b3728883ad8b2ca3985df6e56e91c1e76",
            "2032f7cabb5c12848a202958e3e27f92f9b81cdd2d805131213543ab82605c1f");
        add(profiles, "1.8.9", "1.8.9+build.604",
            "eb49f8288a1b5bcdd0f205db8577fc6a15b9287faaa919e1c9ce343cd15cd72c",
            "56f17bb4b912c7789281a61d09f1f03b6f6dca6cdc7acb195130a37d28f9d38d");
        add(profiles, "1.9.4", "1.9.4+build.604",
            "3bf0c649328ab245804ce21a5b1db66e4ea0e9c53b323587e0b2158b3be84686",
            "fa6303a67447f8b2161765abec2a5b459519cb2087f5772e54f6d20a0374aa20");
        add(profiles, "1.10.2", "1.10.2+build.604",
            "104a131c71185f420b198e2088aa7ba913fb8e565316aae9bdc1e49b57f8794b",
            "2d12c5b192965642a891474f9c8660eb4704490110d3c48f604474aedbf851b8");
        add(profiles, "1.11.2", "1.11.2+build.604",
            "5ad859e145d0a1736573464f94b5cd79a0f8847d31b460fa064d1bdfd67b2d31",
            "2c9194ba9e1625a46d56e217111de18190bc5ca218ea8d87dcbf879669dae88c");
        add(profiles, "1.12.2", "1.12.2+build.604",
            "f980d52f1ba8be6803c76a5582a86b46052432ba213d485e22e3dd6eed8506df",
            "09526920514bcb33b321ae33f59bd193f07ee5614fc0335bd5dfde9685af7e6b");
        add(profiles, "1.13.2", "1.13.2+build.604",
            "dc0bbb600093c29c6b602bac4c3339694ada86557c777977039ca2bedbe079ad",
            "89daade74a11cf9bcee3044bfe64f0ca26ab5299b9ae09c06f2830987b37a6b8");
        return profiles;
    }

    private static void add(
        Map<String, Profile> profiles,
        String version,
        String yarnVersion,
        String intermediarySha256,
        String yarnSha256) {
        if (profiles.put(version, new Profile(yarnVersion, intermediarySha256, yarnSha256)) != null) {
            throw new IllegalStateException("duplicate Legacy Fabric profile " + version);
        }
    }
}
