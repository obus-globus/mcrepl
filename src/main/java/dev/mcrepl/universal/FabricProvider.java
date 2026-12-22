package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact Fabric runtime mapping provider; loader APIs are intentionally outside its compile facade. */
final class FabricProvider {
    private static final String YARN_ENGINE_VERSION = "fabric-yarn-asm-3";
    /** Fabric Loader builds used for the live client and integrated-server runs. */
    private static final Map<String, String> CERTIFIED_LOADERS = new HashMap<String, String>();
    private static final Map<String, Profile> PROFILES = profiles();

    static {
        CERTIFIED_LOADERS.put("1.21.4", "0.17.2");
        CERTIFIED_LOADERS.put("26.2", "0.19.3");
        CERTIFIED_LOADERS.put("26.4.1", "0.20.1");
    }

    private FabricProvider() {}

    static boolean supportsPortableYarn(String version) {
        Profile profile = PROFILES.get(version);
        return profile != null
            && profile.intermediarySha256 != null
            && profile.yarnVersion != null;
    }

    static List<Map<String, Object>> catalogProfiles() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, Profile> entry : PROFILES.entrySet()) {
            String version = entry.getKey();
            Profile profile = entry.getValue();
            List<String> namespaces = !hasOfficialMappings(version)
                ? java.util.Collections.singletonList("yarn")
                : profile.yarnVersion == null
                    ? java.util.Collections.singletonList("mojmap")
                    : java.util.Arrays.asList("mojmap", "yarn");
            result.add(catalogProfile(
                version,
                CERTIFIED_LOADERS.get(version),
                namespaces,
                profile.intermediarySha256 == null ? "official" : "intermediary",
                profile.yarnVersion == null
                    ? (profile.intermediarySha256 == null ? "identity" : "intermediary-" + version)
                    : profile.yarnVersion));
        }
        return result;
    }

    private static Map<String, Object> catalogProfile(
        String version,
        String certifiedLoaderVersion,
        List<String> sourceNamespaces,
        String runtimeNamespace,
        String mappingVersion) {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("loader", "fabric");
        row.put("minecraftVersion", version);
        row.put("certifiedLoaderVersion", certifiedLoaderVersion);
        row.put("sourceNamespaces", sourceNamespaces);
        row.put("runtimeNamespace", runtimeNamespace);
        row.put("mappingVersion", mappingVersion);
        boolean clientCertified = CERTIFIED_LOADERS.containsKey(version);
        boolean serverCertified = clientCertified || "1.16.1".equals(version);
        row.put("dedicatedServerLiveCertified", Boolean.valueOf(serverCertified));
        row.put("clientLiveCertified", Boolean.valueOf(clientCertified));
        row.put("integratedServerLiveCertified", Boolean.valueOf(clientCertified));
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
        if (!"mojmap".equals(sourceNamespace) && !"yarn".equals(sourceNamespace)) {
            throw new IllegalArgumentException(
                "Fabric source namespace is not implemented: " + sourceNamespace
                    + "; use --source-namespace=mojmap or yarn");
        }
        // Fabric's remapped game JAR cannot be hash-matched against an official artifact, so the
        // loader-reported version is the only acceptable identity evidence.
        MappedSourceProvider.ProviderTarget selected = MappedSourceProvider.providerTarget(
            targetInfo, "fabric", "Fabric", requestedVersion, true);
        String version = selected.version;
        String side = selected.side;
        String loaderVersion = selected.requireLoaderVersion("Fabric");
        String runtimeNamespace = selected.runtimeNamespace;
        String rawNamespace = selected.runtimeNamespaceRaw;
        Profile profile = Profile.forVersion(version);
        boolean intermediary = profile.intermediarySha256 != null;
        if (intermediary) {
            if (!"intermediary".equals(rawNamespace) || !"intermediary".equals(runtimeNamespace)) {
                throw new IllegalArgumentException(
                    "Fabric " + version + " provider expected runtime namespace intermediary; detected "
                        + runtimeNamespace + " (raw=" + rawNamespace + ')');
            }
        } else {
            if (!"official".equals(rawNamespace)
                || !"mojmap".equals(runtimeNamespace)) {
                throw new IllegalArgumentException(
                    "Fabric " + version + " provider expected its official/Mojmap runtime; detected "
                        + runtimeNamespace + " (raw=" + rawNamespace + ')');
            }
        }
        if ("yarn".equals(sourceNamespace) && profile.yarnVersion == null) {
            throw new IllegalArgumentException(
                "Fabric " + version + " has no pinned Yarn profile; use --source-namespace=mojmap");
        }
        if ("mojmap".equals(sourceNamespace) && !hasOfficialMappings(version)) {
            throw new IllegalArgumentException(
                "Fabric " + version + " predates official Mojmap artifacts; use --source-namespace=yarn");
        }

        if ("yarn".equals(sourceNamespace)) {
            return resolveYarn(
                selected, loaderVersion, profile,
                MappingArtifacts.materializedGameArtifact(selected.target, "Fabric"),
                cache, offline, refresh, verbose);
        }

        MojangProvider.Resolution official = MojangProvider.resolveOfficial(
            version, side, cache, offline, refresh, verbose);
        IntermediaryBridge bridge = intermediary
            ? intermediaryBridge(version, side, cache, offline, refresh, verbose) : null;

        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        if (!official.mappings.isIdentity()) {
            stages.add(new MappedSourceProvider.Stage(
                "mojmap-to-official", official.namedGameJar, official.mappings));
        }
        if (bridge != null) {
            stages.add(new MappedSourceProvider.Stage(
                "official-to-intermediary", official.runtimeGameJar, bridge.officialToIntermediary));
        }

        Map<String, Object> report = new LinkedHashMap<String, Object>(official.report);
        report.put("provider", "fabric");
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", runtimeNamespace);
        report.put("runtimeNamespaceRaw", rawNamespace);
        report.put("identityProof", "authoritative-fabric-metadata-and-runtime-namespace");
        report.put("mappingPipeline", intermediary
            ? "mojmap->official->intermediary" : "mojmap->official(identity)");
        if (bridge != null) {
            report.put("intermediaryArtifactSha256", bridge.artifactSha256);
            report.put("intermediaryClasses", Integer.valueOf(bridge.officialToIntermediary.classCount()));
            report.put("intermediaryFields", Integer.valueOf(bridge.officialToIntermediary.fieldCount()));
            report.put("intermediaryMethods", Integer.valueOf(bridge.officialToIntermediary.methodCount()));
        }
        return new MappedSourceProvider.Resolution(official.compileClasspath, stages, report);
    }

    private static MappedSourceProvider.Resolution resolveYarn(
        MappedSourceProvider.ProviderTarget selected,
        String loaderVersion,
        Profile profile,
        File targetIntermediaryGameJar,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        String version = selected.version;
        String side = selected.side;
        MojangProvider.Distribution official = MojangProvider.resolveDistribution(
            version, side, cache, offline, refresh);
        IntermediaryBridge bridge = intermediaryBridge(version, side, cache, offline, refresh, verbose);
        ArtifactCache.Resolved yarnArtifact = cache.fetch(
            "fabric",
            "yarn/" + profile.yarnVersion + "/v2",
            new URL("https://maven.fabricmc.net/net/fabricmc/yarn/" + profile.yarnVersion
                + "/yarn-" + profile.yarnVersion + "-v2.jar"),
            "SHA-256",
            profile.yarnSha256,
            ArtifactCache.MAX_METADATA_BYTES,
            offline,
            refresh);
        String yarnText = MappingArtifacts.readTiny(yarnArtifact.file, "Fabric Yarn");
        boolean reversedYarnColumns = reversedYarnColumns(yarnText, version);
        NameMappings parsedYarnMappings = NameMappings.parseTinyV2(
            yarnText, "intermediary", "named");
        // Some archived Yarn v2 artifacts have the conventional intermediary,named header while
        // their actual class/member columns are reversed. Detect this from the pinned artifact,
        // fail on ambiguous input, and normalize the rest of the pipeline to intermediary -> named.
        NameMappings yarnMappings = reversedYarnColumns
            ? parsedYarnMappings.inverted() : parsedYarnMappings;
        if (yarnMappings.classCount() == 0 || yarnMappings.methodCount() == 0) {
            throw new IOException("Yarn mappings contain no classes or methods for " + version);
        }
        YarnCompileJar compile = yarnCompileJar(
            cache, YARN_ENGINE_VERSION, "Yarn", selected, profile.yarnVersion,
            targetIntermediaryGameJar, bridge, yarnArtifact, yarnMappings, verbose);

        List<File> compileClasspath = new ArrayList<File>();
        compileClasspath.add(compile.jar);
        compileClasspath.addAll(official.libraries);
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        stages.add(new MappedSourceProvider.Stage(
            "yarn-to-intermediary", compile.jar, yarnMappings.inverted()));

        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("provider", "fabric");
        report.put("sourceNamespace", "yarn");
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", selected.runtimeNamespace);
        report.put("runtimeNamespaceRaw", selected.runtimeNamespaceRaw);
        report.put("identityProof", "authoritative-fabric-metadata-and-runtime-namespace");
        report.put("mappingPipeline", "yarn->intermediary");
        report.put("mappingVersion", profile.yarnVersion);
        report.put("manifestSha256", official.manifest.sha256);
        report.put("versionMetadataSha256", official.versionMetadata.sha256);
        report.put("distributionArtifactSha256", official.distribution.sha256);
        report.put("gameJarSha256", ArtifactCache.sha256(official.gameJar));
        report.put("intermediaryArtifactSha256", bridge.artifactSha256);
        report.put("yarnArtifactSha256", yarnArtifact.sha256);
        report.put("yarnArtifactColumns", reversedYarnColumns
            ? "named-intermediary-normalized" : "intermediary-named");
        report.put("yarnClasses", Integer.valueOf(yarnMappings.classCount()));
        report.put("yarnFields", Integer.valueOf(yarnMappings.fieldCount()));
        report.put("yarnMethods", Integer.valueOf(yarnMappings.methodCount()));
        compile.report(report);
        return new MappedSourceProvider.Resolution(compileClasspath, stages, report);
    }

    /**
     * Builds the named Yarn compile JAR from the target's own intermediary game JAR when it exposes
     * one, otherwise from the bridge's intermediary JAR generated from the official distribution.
     */
    static YarnCompileJar yarnCompileJar(
        ArtifactCache cache,
        String engineVersion,
        final String label,
        MappedSourceProvider.ProviderTarget selected,
        final String yarnVersion,
        File targetIntermediaryGameJar,
        IntermediaryBridge bridge,
        ArtifactCache.Resolved yarnArtifact,
        final NameMappings yarnMappings,
        final boolean verbose) throws Exception {
        final String version = selected.version;
        final String side = selected.side;
        final File compileInput = targetIntermediaryGameJar == null
            ? bridge.intermediaryJar() : targetIntermediaryGameJar;
        String compileInputKind = targetIntermediaryGameJar == null
            ? "generated-official-to-intermediary" : "authenticated-target-intermediary";
        String compileInputSha256 = ArtifactCache.sha256(compileInput);
        String preparedKey = engineVersion + '\n' + version + '\n' + side + '\n'
            + compileInputKind + '\n' + compileInputSha256 + '\n'
            + bridge.artifactSha256 + '\n' + yarnArtifact.sha256;
        File jar = cache.prepared(preparedKey, new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                if (verbose) {
                    System.err.println("[mcrepl] generating " + label + ' ' + side
                        + " compile JAR for " + version + " using " + yarnVersion);
                }
                MojangProvider.remapJar(
                    compileInput,
                    output,
                    yarnMappings.namedToObfuscated(ClassHierarchy.fromJar(compileInput)));
            }
        });
        return new YarnCompileJar(jar, compileInputKind, compileInputSha256);
    }

    /** Exact official/intermediary edge reusable independently of the target loader. */
    static IntermediaryBridge intermediaryBridge(
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Profile profile = Profile.forVersion(version);
        if (profile.intermediarySha256 == null) {
            throw new IllegalArgumentException(
                "Fabric " + version + " has no official->intermediary mapping edge");
        }
        return intermediaryBridge(
            "fabric", YARN_ENGINE_VERSION, "Fabric",
            new URL("https://maven.fabricmc.net/net/fabricmc/intermediary/" + version
                + "/intermediary-" + version + ".jar"),
            profile.intermediarySha256, version, side, cache, offline, refresh, verbose);
    }

    /** Fetches a pinned Tiny v1 official-to-intermediary artifact for Fabric or Legacy Fabric. */
    static IntermediaryBridge intermediaryBridge(
        String provider,
        String engineVersion,
        String label,
        URL url,
        String sha256,
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        ArtifactCache.Resolved artifact = cache.fetch(
            provider, "intermediary/" + version, url, "SHA-256", sha256,
            ArtifactCache.MAX_METADATA_BYTES, offline, refresh);
        return intermediaryBridge(
            provider, engineVersion, label, MappingArtifacts.readTiny(artifact.file, label + " Intermediary"),
            artifact.sha256, version, side, cache, offline, refresh, verbose);
    }

    /** Builds the bridge from Tiny v1 text taken from the pinned artifact named by {@code artifactSha256}. */
    static IntermediaryBridge intermediaryBridge(
        String provider,
        String engineVersion,
        String label,
        String tiny,
        String artifactSha256,
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        NameMappings mappings = NameMappings.parseTinyV1(tiny);
        if (mappings.classCount() == 0 || mappings.methodCount() == 0) {
            throw new IOException(label + " Intermediary mappings are empty for " + version);
        }
        MojangProvider.Distribution distribution = MojangProvider.resolveDistribution(
            version, side, cache, offline, refresh);
        String officialSha256 = ArtifactCache.sha256(distribution.gameJar);
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("edge", "official->intermediary");
        report.put("provider", provider);
        report.put("minecraftVersion", version);
        report.put("side", side);
        report.put("artifactSha256", artifactSha256);
        report.put("officialJarSha256", officialSha256);
        String preparedKey = engineVersion + "\nportable-intermediary\n" + version + '\n' + side + '\n'
            + officialSha256 + '\n' + artifactSha256;
        return new IntermediaryBridge(
            distribution.gameJar, mappings, artifactSha256, report,
            cache, preparedKey, label + ' ' + side + " intermediary JAR for " + version, verbose);
    }

    /** Portable Yarn source names ending in intermediary, with no Fabric runtime required. */
    static MappedSourceProvider.Resolution resolvePortableYarn(
        String version,
        String side,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("loader", "fabric");
        target.put("distributionSide", side);
        target.put("minecraftVersion", version);
        target.put("minecraftVersionConfidence", "authoritative");
        target.put("loaderVersion", "mapping-graph");
        target.put("runtimeNamespace", "intermediary");
        target.put("runtimeNamespaceRaw", "intermediary");
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("target", target);
        return resolve(info, "yarn", version, cache, offline, refresh, verbose);
    }

    private static boolean reversedYarnColumns(String text, String version) throws IOException {
        int conventional = 0;
        int reversed = 0;
        String[] lines = text.split("\\r?\\n");
        for (int index = 1; index < lines.length; index++) {
            String[] columns = lines[index].split("\\t", -1);
            if (columns.length != 3 || !"c".equals(columns[0])) continue;
            boolean firstIntermediary = intermediaryClassName(columns[1]);
            boolean secondIntermediary = intermediaryClassName(columns[2]);
            if (firstIntermediary && !secondIntermediary) conventional++;
            if (!firstIntermediary && secondIntermediary) reversed++;
        }
        if (conventional == reversed) {
            throw new IOException(
                "cannot determine Yarn namespace-column orientation for " + version
                    + " (conventional=" + conventional + ", reversed=" + reversed + ')');
        }
        return reversed > conventional;
    }

    private static boolean intermediaryClassName(String internalName) {
        String prefix = "net/minecraft/class_";
        if (!internalName.startsWith(prefix) || internalName.length() == prefix.length()) {
            return false;
        }
        int end = internalName.indexOf('$', prefix.length());
        if (end < 0) end = internalName.length();
        for (int index = prefix.length(); index < end; index++) {
            if (!Character.isDigit(internalName.charAt(index))) return false;
        }
        return end > prefix.length();
    }

    private static final class Profile {
        final String intermediarySha256;
        final String yarnVersion;
        final String yarnSha256;

        Profile(String intermediarySha256, String yarnVersion, String yarnSha256) {
            this.intermediarySha256 = intermediarySha256;
            this.yarnVersion = yarnVersion;
            this.yarnSha256 = yarnSha256;
        }

        static Profile forVersion(String version) {
            Profile profile = PROFILES.get(version);
            if (profile != null) return profile;
            throw new IllegalArgumentException(
                "the Fabric mapping provider has no profile for " + version
                    + "; supported versions: " + PROFILES.keySet());
        }
    }

    private static Map<String, Profile> profiles() {
        Map<String, Profile> profiles = new LinkedHashMap<String, Profile>();
        identity(profiles, "26.4.1");
        identity(profiles, "26.4");
        identity(profiles, "26.3");
        identity(profiles, "26.2");
        identity(profiles, "26.1.2");
        identity(profiles, "26.1.1");
        identity(profiles, "26.1");
        add(profiles, "1.21.11", "886da9b21bf26b24a18960ec868612630821f161d7e8b23cd64bbaa51298cabc");
        add(profiles, "1.21.10", "d11ecd24a935d06d5d84de6cea0680248f4fdb0af01c6356537f654d30b179d3");
        add(profiles, "1.21.9", "f967f700e22c700e08d112b1605f3f5974d9a77ad1edbe10880fd930f8e3e047");
        add(profiles, "1.21.8", "6e20d89719a0239ef93e9ee2548f1e45b61b186676d615127015474b06647395");
        add(profiles, "1.21.7", "a6e215edeb3a21fee3fb6e642b096afe6266a70dc51fd47c54ea524b16641376");
        add(profiles, "1.21.6", "6a5fe8a17708ea5a0d16e3ed9e91f8a77e8e1d5a4a251d96e6f6f0dd9de4c341");
        add(profiles, "1.21.5", "391a92396f2a3f8abbd6e8c67121cec374e5253189228370885939691812ec84");
        add(profiles, "1.21.4", "6aea9971d72e14f03f2c167ee2c24edd5eb0a59fc3eaedcbdf5c2ad0f0c36786",
            "1.21.4+build.8", "a7a042f45ebc0384d5b72c926a435695610380c1a4dab0992fa8dd0aa386f960");
        add(profiles, "1.21.3", "c595ab903ddac4472aac65bd9883b2fccf9095e1a6a62a52f4d7d0f79eaf730e");
        add(profiles, "1.21.2", "d484c72e9b4c010ad5be43122eebb4a90b32aedba64eb460d294f90f7f902f3a");
        add(profiles, "1.21.1", "6059157dfb4a536ec151697004f74f6004b7d346b289c2f89849e0e585aa36fa");
        add(profiles, "1.21", "922a24a6ba124abb8e8140647ee855fc643373a930b5e3363aacc0262e748da0");
        add(profiles, "1.20.6", "64c949a6c94a7d8559f494e6fa1ad551abe49acc00af4a237b5c1f9cd77124e2");
        add(profiles, "1.20.5", "9601c13ca19c06d4b37729010acc18fb30b0c52658336e5a541be5399b8ad286");
        add(profiles, "1.20.4", "e02f1f4f81d05de83bb253e2d75d78335c19edee803e34fc6eb4e834baaf8b46");
        add(profiles, "1.20.3", "716a6dee722d5db2f086a6d1640c903499621eb688c389e53f5742d99bc5fcc4");
        add(profiles, "1.20.2", "eb7292226a6a3c07e3545898ee463f7990eb6c840a5971a8a5e73804c84d7e67");
        add(profiles, "1.20.1", "caa3fd87dd353fc826a109a2d16f886d6519b47422e3a77cfa0ba8be5829a21e");
        add(profiles, "1.20", "297816a8f98570a5f502a530fb6af121a1725835a02c09baeeff8d5ac3fe24cd");
        add(profiles, "1.19.4", "c18dfa919ef8539a679682be9db2534c7cea95ec841b5dc488625aa03be05b36");
        add(profiles, "1.19.3", "ae08eb459342986c4af0dc664e7224710105c57c19b4d9e693cb436afc30c658");
        add(profiles, "1.19.2", "a98525d120f1fca94c224253ebf6f0206a0e401f1797139c40977cc6bdf58e07");
        add(profiles, "1.19.1", "4a50aa4d904d59258581c2907c914dd336a33167af4b10b03aaf73aa51cfc620");
        add(profiles, "1.19", "38a68bc3395ee20e602d8cefdb1900310dead225fde16a95e4d7faf58b15684d");
        add(profiles, "1.18.2", "c81ff5f544881baa84eb5b04720805bb9fed40494715688fc881655cdf4b352e");
        add(profiles, "1.18.1", "290af99ea3d9d2c1cd0dfeb3620f521b7de655bcd2474ca1b13bdafdd513dfe5");
        add(profiles, "1.18", "d25ddef8d9bccd87857e8f59897d42097a9b4cc04cba126c2c0125df36fe4ac2");
        add(profiles, "1.17.1", "5e2c014969682e99b5d0b79c8f2eeb7ae204703e3f51c7cc2d6b19f548647080");
        add(profiles, "1.17", "87da075b93bfdaa21d5d09b980d468d25a808c59a79b2a12030a71e3c79639ec");
        add(profiles, "1.16.5", "81ce6ae1ac18393416227a0afb805b1923b88a3aed308966ccc3f1badf61d4e2");
        add(profiles, "1.16.4", "d973debe0878c33c06393d896c8c1905121166e02b77ab85b54c50e896ea9e33");
        add(profiles, "1.16.3", "e26cf0c4a32e0555b0a5494d556951cc545ecd7c4d822c7e57fb5673a22624ad");
        add(profiles, "1.16.2", "c34780e171797f21ecd17a5c28c9670fbafc34da8c80c3da7ba65547f0c1c941");
        add(profiles, "1.16.1", "11a04e6faa68d9b9ac5c499e6382e0223b83ee95635a07b9b190ea0ac4b20df6");
        add(profiles, "1.16", "a1c5ecde1a86c89a6d653dd8fd18ea840592609decfb242ce6921d3d2742b1b9");
        add(profiles, "1.15.2", "39733282ac7ea8010506abbec1c143522a812cde1cd4903a0d8b88ced9f64205");
        add(profiles, "1.15.1", "653fa940ff9f075cf1f83af04f92d51342735d10e93c2f630565ae505d69f1a9");
        add(profiles, "1.15", "5c8cc27b721109079f7cf146e74109f75e700896b9d2cddd7f511fdaec678499");
        add(profiles, "1.14.4", "4a04f2966028194e33a45f0ca89b15d4595ecde4f0ac5e845aec46e7f7f3a44f");
        add(profiles, "1.14.3", "22fa72b7c4d6e55d2c04e5d713995fcc9d0798e352b1348e16072673baec24ce",
            "1.14.3+build.13", "ad9e77f907cfc6780fb348ad4b3a948ffc8cea3bfe50abcc792428645e49e06e");
        add(profiles, "1.14.2", "d870d315d71bd344f56f27a91dd855e63bf5f05f45124081917224520b1476a6",
            "1.14.2+build.7", "3c91c928d10797ba688b1f7e61063fd4bc56a3ee0f66fa2609ef960ec08b239b");
        add(profiles, "1.14.1", "dba29df6bee6a55390d5dd3754397048456d0037fdefbb921bbf157da9f95fb8",
            "1.14.1+build.10", "f9462af25135abeb22cbdec829cc8618b1a8dd902f17259abfbe7399a222a630");
        add(profiles, "1.14", "c33b213dc5bf826430f071bfc3d8c2f4a22ab5e284628fb6eb51174c9bab723a",
            "1.14+build.21", "0233edadf36a28099f6bb86e920c423b728ab5d75618da9046d92d287f12de64");
        return profiles;
    }

    private static void identity(Map<String, Profile> profiles, String version) {
        put(profiles, version, new Profile(null, null, null));
    }

    private static void add(Map<String, Profile> profiles, String version, String intermediarySha256) {
        add(profiles, version, intermediarySha256, null, null);
    }

    private static void add(
        Map<String, Profile> profiles,
        String version,
        String intermediarySha256,
        String yarnVersion,
        String yarnSha256) {
        put(profiles, version, new Profile(intermediarySha256, yarnVersion, yarnSha256));
    }

    private static boolean hasOfficialMappings(String version) {
        return !("1.14".equals(version) || "1.14.1".equals(version)
            || "1.14.2".equals(version) || "1.14.3".equals(version));
    }

    private static void put(Map<String, Profile> profiles, String version, Profile profile) {
        if (profiles.put(version, profile) != null) {
            throw new IllegalStateException("duplicate Fabric mapping profile " + version);
        }
    }

    /** Exact official->intermediary edge; the intermediary game JAR is generated only on request. */
    static final class IntermediaryBridge {
        final File officialJar;
        final NameMappings officialToIntermediary;
        final String artifactSha256;
        final Map<String, Object> report;
        private final ArtifactCache cache;
        private final String preparedKey;
        private final String description;
        private final boolean verbose;
        private File intermediaryJar;

        IntermediaryBridge(
            File officialJar,
            NameMappings officialToIntermediary,
            String artifactSha256,
            Map<String, Object> report,
            ArtifactCache cache,
            String preparedKey,
            String description,
            boolean verbose) {
            this.officialJar = officialJar;
            this.officialToIntermediary = officialToIntermediary;
            this.artifactSha256 = artifactSha256;
            this.report = report;
            this.cache = cache;
            this.preparedKey = preparedKey;
            this.description = description;
            this.verbose = verbose;
        }

        File intermediaryJar() throws Exception {
            if (intermediaryJar == null) {
                intermediaryJar = cache.prepared(preparedKey, new ArtifactCache.PreparedBuilder() {
                    @Override
                    public void build(File output) throws Exception {
                        if (verbose) System.err.println("[mcrepl] generating " + description);
                        MojangProvider.remapJar(
                            officialJar, output,
                            officialToIntermediary.namedToObfuscated(ClassHierarchy.fromJar(officialJar)));
                    }
                });
                report.put("intermediaryJarSha256", ArtifactCache.sha256(intermediaryJar));
            }
            return intermediaryJar;
        }
    }

    static final class YarnCompileJar {
        final File jar;
        final String inputKind;
        final String inputSha256;

        YarnCompileJar(File jar, String inputKind, String inputSha256) {
            this.jar = jar;
            this.inputKind = inputKind;
            this.inputSha256 = inputSha256;
        }

        void report(Map<String, Object> report) throws Exception {
            report.put("yarnCompileInput", inputKind);
            report.put("yarnCompileInputSha256", inputSha256);
            report.put("compileJar", jar.getCanonicalPath());
            report.put("compileJarSha256", ArtifactCache.sha256(jar));
        }
    }
}
