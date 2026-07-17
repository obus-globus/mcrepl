package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact Legacy Fabric Intermediary/Yarn provider; loader APIs stay opt-in. */
final class LegacyFabricProvider {
    private static final String ENGINE_VERSION = "legacy-fabric-yarn-asm-1";

    private LegacyFabricProvider() {}

    static List<Map<String, Object>> catalogProfiles() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        result.add(catalogProfile("1.7.10", "0.19.3", Profile.forVersion("1.7.10")));
        result.add(catalogProfile("1.12.2", "0.19.3", Profile.forVersion("1.12.2")));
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
        NameMappings intermediaryMappings = NameMappings.parseTinyV1(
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

        final File targetGameJar = MappingArtifacts.materializedGameArtifact(
            target, "Legacy Fabric");
        if (targetGameJar == null) {
            throw new IllegalArgumentException(
                "Legacy Fabric target exposes no materialized game artifact; cannot build an exact compile JAR");
        }
        final String targetGameSha256 = ArtifactCache.sha256(targetGameJar);
        String preparedKey = ENGINE_VERSION + '\n' + version + '\n' + side + '\n'
            + targetGameSha256 + '\n' + intermediaryArtifact.sha256 + '\n' + yarnArtifact.sha256;
        final File yarnGameJar = cache.prepared(preparedKey, new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                if (verbose) {
                    System.err.println("[mcrepl] generating Legacy Yarn " + side
                        + " compile JAR for " + version + " using " + profile.yarnVersion);
                }
                MojangProvider.remapJar(
                    targetGameJar,
                    output,
                    yarnMappings.namedToObfuscated(ClassHierarchy.fromJar(targetGameJar)));
            }
        });

        List<File> compileClasspath = new ArrayList<File>();
        compileClasspath.add(yarnGameJar);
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
        report.put("intermediaryArtifactSha256", intermediaryArtifact.sha256);
        report.put("intermediaryClasses", Integer.valueOf(intermediaryMappings.classCount()));
        report.put("intermediaryFields", Integer.valueOf(intermediaryMappings.fieldCount()));
        report.put("intermediaryMethods", Integer.valueOf(intermediaryMappings.methodCount()));
        report.put("yarnArtifactSha256", yarnArtifact.sha256);
        report.put("yarnClasses", Integer.valueOf(yarnMappings.classCount()));
        report.put("yarnFields", Integer.valueOf(yarnMappings.fieldCount()));
        report.put("yarnMethods", Integer.valueOf(yarnMappings.methodCount()));
        report.put("yarnCompileInput", "authenticated-target-intermediary");
        report.put("yarnCompileInputSha256", targetGameSha256);
        report.put("compileJar", yarnGameJar.getCanonicalPath());
        report.put("compileJarSha256", ArtifactCache.sha256(yarnGameJar));
        return new MappedSourceProvider.Resolution(compileClasspath, stages, report);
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
            if ("1.7.10".equals(version)) {
                return new Profile(
                    "1.7.10+build.603",
                    "ba6908f7b7bb627dfe26d6f6263befbb46b9d0fea18fbd3678e8bce21f099171",
                    "2a1c17bdd5d88ebdc0c14bc806db2d9071d2261322871f8f0f28e54cf6e3ae9b");
            }
            if ("1.12.2".equals(version)) {
                return new Profile(
                    "1.12.2+build.604",
                    "f980d52f1ba8be6803c76a5582a86b46052432ba213d485e22e3dd6eed8506df",
                    "09526920514bcb33b321ae33f59bd193f07ee5614fc0335bd5dfde9685af7e6b");
            }
            throw new IllegalArgumentException(
                "the Legacy Fabric Yarn provider currently supports 1.7.10 and 1.12.2; requested "
                    + version);
        }
    }
}
