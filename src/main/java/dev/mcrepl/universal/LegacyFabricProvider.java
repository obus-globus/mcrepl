package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Exact Legacy Fabric Intermediary/Yarn provider; loader APIs stay opt-in. */
final class LegacyFabricProvider {
    private static final String ENGINE_VERSION = "legacy-fabric-yarn-asm-1";
    /** Legacy-Fabric/Legacy-Intermediaries master, which publishes net.legacyfabric:intermediary. */
    private static final String INTERMEDIARY_SOURCE_COMMIT = "62811c1a0c85a62bdd6a6dfb4bad8301d4204748";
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
        boolean verbose) throws Exception {
        if (!"yarn".equals(sourceNamespace)) {
            throw new IllegalArgumentException(
                "Legacy Fabric source namespace is not implemented: " + sourceNamespace
                    + "; use --source-namespace=yarn");
        }
        // Like Fabric, the remapped game JAR cannot prove an explicit --minecraft.
        MappedSourceProvider.ProviderTarget selected = MappedSourceProvider.providerTarget(
            targetInfo, "legacy-fabric", "Legacy Fabric", requestedVersion, true);
        String version = selected.version;
        String side = selected.side;
        String loaderVersion = selected.requireLoaderVersion("Legacy Fabric");
        if (!"intermediary".equals(selected.runtimeNamespace)
            || !"intermediary".equals(selected.runtimeNamespaceRaw)) {
            throw new IllegalArgumentException(
                "Legacy Fabric provider expected runtime namespace intermediary; detected "
                    + selected.runtimeNamespace + " (raw=" + selected.runtimeNamespaceRaw + ')');
        }

        Profile profile = Profile.forVersion(version);
        // The official distribution supplies the libraries that client game JARs do not shade,
        // even when the target's own intermediary JAR is the compile input.
        MojangProvider.Distribution official = MojangProvider.resolveDistribution(
            version, side, cache, offline, refresh);
        FabricProvider.IntermediaryBridge bridge = intermediaryBridge(
            version, side, cache, offline, refresh, verbose);
        ArtifactCache.Resolved yarnArtifact = cache.fetch(
            "legacy-fabric",
            "yarn/" + profile.yarnVersion + "/v2",
            new URL("https://maven.legacyfabric.net/net/legacyfabric/yarn/" + profile.yarnVersion
                + "/yarn-" + profile.yarnVersion + "-v2.jar"),
            "SHA-256",
            profile.yarnSha256,
            ArtifactCache.MAX_METADATA_BYTES,
            offline,
            refresh);
        NameMappings yarnMappings = NameMappings.parseTinyV2(
            MappingArtifacts.readTiny(yarnArtifact.file, "Legacy Yarn"),
            "intermediary",
            "named");
        if (yarnMappings.classCount() == 0 || yarnMappings.methodCount() == 0) {
            throw new IOException("Legacy Yarn mappings are empty for " + version);
        }
        FabricProvider.YarnCompileJar compile = FabricProvider.yarnCompileJar(
            cache, ENGINE_VERSION, "Legacy Yarn", selected, profile.yarnVersion,
            MappingArtifacts.materializedGameArtifact(selected.target, "Legacy Fabric"),
            bridge, yarnArtifact, yarnMappings, verbose);

        List<File> compileClasspath = new ArrayList<File>();
        compileClasspath.add(compile.jar);
        compileClasspath.addAll(official.libraries);
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        stages.add(new MappedSourceProvider.Stage(
            "legacy-yarn-to-intermediary", compile.jar, yarnMappings.inverted()));

        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "legacy-fabric");
        report.put("sourceNamespace", "yarn");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", selected.runtimeNamespace);
        report.put("runtimeNamespaceRaw", selected.runtimeNamespaceRaw);
        report.put("identityProof", "authoritative-legacy-fabric-metadata-and-runtime-namespace");
        report.put("mappingPipeline", "legacy-yarn->intermediary");
        report.put("mappingVersion", profile.yarnVersion);
        report.put("manifestSha256", official.manifest.sha256);
        report.put("versionMetadataSha256", official.versionMetadata.sha256);
        report.put("distributionArtifactSha256", official.distribution.sha256);
        report.put("gameJarSha256", ArtifactCache.sha256(official.gameJar));
        report.put("intermediaryArtifactSha256", bridge.artifactSha256);
        report.put("intermediaryClasses", Integer.valueOf(bridge.officialToIntermediary.classCount()));
        report.put("intermediaryFields", Integer.valueOf(bridge.officialToIntermediary.fieldCount()));
        report.put("intermediaryMethods", Integer.valueOf(bridge.officialToIntermediary.methodCount()));
        report.put("yarnArtifactSha256", yarnArtifact.sha256);
        report.put("yarnClasses", Integer.valueOf(yarnMappings.classCount()));
        report.put("yarnFields", Integer.valueOf(yarnMappings.fieldCount()));
        report.put("yarnMethods", Integer.valueOf(yarnMappings.methodCount()));
        compile.report(report);
        return new MappedSourceProvider.Resolution(compileClasspath, stages, report);
    }

    /**
     * Exact Legacy Fabric official/intermediary edge for cross-loader source namespaces.
     *
     * <p>Legacy Fabric's Maven is a single self-hosted server. Each intermediary JAR only wraps
     * {@code mappings/<version>.tiny} of the upstream repository, so when the JAR is unavailable the
     * same Tiny file is taken from the commit those JARs were published from, under its own pin.
     */
    static FabricProvider.IntermediaryBridge intermediaryBridge(
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Profile profile = Profile.forVersion(version);
        try {
            return FabricProvider.intermediaryBridge(
                "legacy-fabric", ENGINE_VERSION, "Legacy Fabric",
                intermediaryJar(version), profile.intermediarySha256,
                version, side, cache, offline, refresh, verbose);
        } catch (IOException mavenUnavailable) {
            ArtifactCache.Resolved tiny;
            try {
                tiny = intermediarySource(version, cache, offline, refresh);
            } catch (IOException sourceUnavailable) {
                mavenUnavailable.addSuppressed(sourceUnavailable);
                throw mavenUnavailable;
            }
            System.err.println("[mcrepl] Legacy Fabric Maven unavailable for " + version + " Intermediary ("
                + mavenUnavailable.getMessage() + "); using the pinned upstream Tiny source");
            return FabricProvider.intermediaryBridge(
                "legacy-fabric", ENGINE_VERSION, "Legacy Fabric",
                new String(Files.readAllBytes(tiny.file.toPath()), StandardCharsets.UTF_8), tiny.sha256,
                version, side, cache, offline, refresh, verbose);
        }
    }

    /** The upstream Tiny file inside the published intermediary JAR, verified by its own pin. */
    static ArtifactCache.Resolved intermediarySource(
        String version,
        ArtifactCache cache,
        boolean offline,
        boolean refresh) throws Exception {
        return cache.fetch(
            "legacy-fabric",
            "intermediary-source/" + version,
            new URL("https://raw.githubusercontent.com/Legacy-Fabric/Legacy-Intermediaries/"
                + INTERMEDIARY_SOURCE_COMMIT + "/mappings/" + version + ".tiny"),
            "SHA-256",
            Profile.forVersion(version).intermediaryTinySha256,
            ArtifactCache.MAX_METADATA_BYTES,
            offline,
            refresh);
    }

    static URL intermediaryJar(String version) throws IOException {
        return new URL("https://maven.legacyfabric.net/net/legacyfabric/intermediary/" + version
            + "/intermediary-" + version + ".jar");
    }

    static Set<String> versions() {
        return PROFILES.keySet();
    }

    static String intermediaryJarSha256(String version) {
        return Profile.forVersion(version).intermediarySha256;
    }

    static String intermediaryTinySha256(String version) {
        return Profile.forVersion(version).intermediaryTinySha256;
    }

    private static final class Profile {
        final String yarnVersion;
        final String intermediarySha256;
        final String intermediaryTinySha256;
        final String yarnSha256;

        Profile(String yarnVersion, String intermediarySha256, String intermediaryTinySha256, String yarnSha256) {
            this.yarnVersion = yarnVersion;
            this.intermediarySha256 = intermediarySha256;
            this.intermediaryTinySha256 = intermediaryTinySha256;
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
            "da1c4b071be74ca7768177f3eba530ee303c662c033c211d6b591c88b1044475",
            "2a1c17bdd5d88ebdc0c14bc806db2d9071d2261322871f8f0f28e54cf6e3ae9b");
        add(profiles, "1.8", "1.8+build.604",
            "c5d4d7f57fede92d8344aa62949e7d9e873e7435767684cd7033c90d8bcfccff",
            "a0af73b4d6a97df0086cbe690a559cf5aeead20649e27815273335777a200fd3",
            "bd19c5a477b1a08a85be07db5588d177be57c31e0ee1729a5126ba9a546811fc");
        add(profiles, "1.8.1", "1.8.1+build.604",
            "b18843082dd094afa86698d4c5499084706a783694bacb7cabb1dad492bfe58e",
            "fea968a862cf5089ccf8fb21eade328918696011e31bbd34f5d8c9d8d1c08cdf",
            "e4e6126952a0d22225ea952905bad969b1ed4462c9ab5bb1b528ecb2de845a01");
        add(profiles, "1.8.2", "1.8.2+build.604",
            "4a5f8730131ebbe587449f201f45d486043b7fe6c8f02f399187f9eccf7e256f",
            "bea26af8c04a757cc08186c159ca49294c444f2162b0ac112ad4d0c547683bc5",
            "81430c9ffdbea0ac82d74d2a2b49f9e7abcf2119d5843059f221a8ab3a708175");
        add(profiles, "1.8.3", "1.8.3+build.604",
            "4a5f8730131ebbe587449f201f45d486043b7fe6c8f02f399187f9eccf7e256f",
            "bea26af8c04a757cc08186c159ca49294c444f2162b0ac112ad4d0c547683bc5",
            "9926ef41c7451923cd6e069fc3f78d08136e668d125d1d08df6a52e7f35255c2");
        add(profiles, "1.8.4", "1.8.4+build.604",
            "49665354bc0f278659a8615ce1e7433e5cc7af9fec078b225370b57ef0a52bf7",
            "02482d53c786da4c2b35f7f629fbd88e0c0786967d4dad3d4306273e68a03f18",
            "5249de0dd550b6841f89f5162c8150f85d0ebcd73974deda3cb0a44cc4e8ef05");
        add(profiles, "1.8.5", "1.8.5+build.604",
            "acdf9fe7bb4a4b7e8a26fb06f04f626cbeeb3f0464e7f951ad00b537ff9ee7c7",
            "91ae12aeaabd9e01dd3def48eda7cd5181dff0271a26045231ba7b2cd24ca7c4",
            "c24db874a5c77996a04a3b630ea4781dbeb92d16e2646e3faf62e77bd594ff9c");
        add(profiles, "1.8.6", "1.8.6+build.603",
            "400061a022e9f09e4730518c36db2a75b8d5e25781deb11f58817a5a6eb6d11f",
            "c0e1d49edc0d5f42794922bb248b013f3ac6d6677ac624246fa276a2294ab38b",
            "76137b387f05d50a0322dbc73ff452e3f3379226824906f34190bc7240bb0b04");
        add(profiles, "1.8.7", "1.8.7+build.604",
            "dbe0b7bdbedc7b59914b089afd8117218ad4e23f6373acf9d1a1b27869494cb0",
            "b97124a11a4a69ff42b919e4bf2ad6618a054e4a2de2000da7d297e06dd9198a",
            "dc07ccdfcbf895947af63f92ef6ea0edde756a2880557372b0f008fe942d4bad");
        add(profiles, "1.8.8", "1.8.8+build.604",
            "7ca5e303877caff0eecf8303ea0aad8b3728883ad8b2ca3985df6e56e91c1e76",
            "540d85e1df677881ecfebfef08979454f22623f2659c702c057b5a00319a97ab",
            "2032f7cabb5c12848a202958e3e27f92f9b81cdd2d805131213543ab82605c1f");
        add(profiles, "1.8.9", "1.8.9+build.604",
            "eb49f8288a1b5bcdd0f205db8577fc6a15b9287faaa919e1c9ce343cd15cd72c",
            "57cea02d62120b9abc864eefe1a06feec12bd14573c33db58070c1e500a8f1f1",
            "56f17bb4b912c7789281a61d09f1f03b6f6dca6cdc7acb195130a37d28f9d38d");
        add(profiles, "1.9.4", "1.9.4+build.604",
            "3bf0c649328ab245804ce21a5b1db66e4ea0e9c53b323587e0b2158b3be84686",
            "a500a932334c0278372dc1dd0d3e131099d1a97761af78aa2a427c920ef0dcdb",
            "fa6303a67447f8b2161765abec2a5b459519cb2087f5772e54f6d20a0374aa20");
        add(profiles, "1.10.2", "1.10.2+build.604",
            "104a131c71185f420b198e2088aa7ba913fb8e565316aae9bdc1e49b57f8794b",
            "10e282a6f7668845073d852f8c9185ac5c7e24d698a277c034ec9e60f984040c",
            "2d12c5b192965642a891474f9c8660eb4704490110d3c48f604474aedbf851b8");
        add(profiles, "1.11.2", "1.11.2+build.604",
            "5ad859e145d0a1736573464f94b5cd79a0f8847d31b460fa064d1bdfd67b2d31",
            "cc87be074122714204490c902adc2240979b59bc7e981ca3f50d9bc9a6152b37",
            "2c9194ba9e1625a46d56e217111de18190bc5ca218ea8d87dcbf879669dae88c");
        add(profiles, "1.12.2", "1.12.2+build.604",
            "f980d52f1ba8be6803c76a5582a86b46052432ba213d485e22e3dd6eed8506df",
            "532c3d073c310f511c808515a4d09671a14024c56191a4dc75b02c50cf4ccf74",
            "09526920514bcb33b321ae33f59bd193f07ee5614fc0335bd5dfde9685af7e6b");
        add(profiles, "1.13.2", "1.13.2+build.604",
            "dc0bbb600093c29c6b602bac4c3339694ada86557c777977039ca2bedbe079ad",
            "daea1ea35ffb522fe1e9cc39bb18af42a88482374b269d72c10ecd54e8f44104",
            "89daade74a11cf9bcee3044bfe64f0ca26ab5299b9ae09c06f2830987b37a6b8");
        return profiles;
    }

    private static void add(
        Map<String, Profile> profiles,
        String version,
        String yarnVersion,
        String intermediarySha256,
        String intermediaryTinySha256,
        String yarnSha256) {
        if (profiles.put(version, new Profile(yarnVersion, intermediarySha256, intermediaryTinySha256, yarnSha256)) != null) {
            throw new IllegalStateException("duplicate Legacy Fabric profile " + version);
        }
    }
}
