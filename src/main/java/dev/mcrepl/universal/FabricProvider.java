package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Exact Fabric runtime mapping provider; loader APIs are intentionally outside its compile facade. */
final class FabricProvider {
    private static final String INTERMEDIARY_1_21_4_SHA256 =
        "6aea9971d72e14f03f2c167ee2c24edd5eb0a59fc3eaedcbdf5c2ad0f0c36786";
    private static final String YARN_1_21_4 = "1.21.4+build.8";
    private static final String YARN_1_21_4_V2_SHA256 =
        "a7a042f45ebc0384d5b72c926a435695610380c1a4dab0992fa8dd0aa386f960";
    private static final String YARN_ENGINE_VERSION = "fabric-yarn-asm-1";

    private FabricProvider() {}

    static MappedSourceProvider.Resolution resolve(
        Map<String, Object> targetInfo,
        String sourceNamespace,
        String requestedVersion,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        boolean verbose) throws Exception {
        Map<String, Object> target = object(targetInfo.get("target"), "target identity");
        if (!"fabric".equals(string(target.get("loader")))) {
            throw new IllegalArgumentException("the Fabric provider requires a Fabric target");
        }
        String side = string(target.get("distributionSide"));
        if (!"dedicated-server".equals(side) && !"client".equals(side)) {
            throw new IllegalArgumentException(
                "the Fabric provider requires a client or dedicated-server distribution; detected side=" + side);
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
                "Fabric mapped source requires an authoritative target Minecraft version");
        }
        String loaderVersion = string(target.get("loaderVersion"));
        if (loaderVersion == null || loaderVersion.isEmpty()) {
            throw new IllegalArgumentException("Fabric Loader version evidence is absent");
        }

        String rawNamespace = string(target.get("runtimeNamespaceRaw"));
        String runtimeNamespace = string(target.get("runtimeNamespace"));
        if (rawNamespace == null) rawNamespace = runtimeNamespace;
        boolean intermediary;
        if ("1.21.4".equals(version)) {
            intermediary = true;
            if (!"intermediary".equals(rawNamespace) || !"intermediary".equals(runtimeNamespace)) {
                throw new IllegalArgumentException(
                    "Fabric 1.21.4 provider expected runtime namespace intermediary; detected "
                        + runtimeNamespace + " (raw=" + rawNamespace + ')');
            }
        } else if ("26.2".equals(version)) {
            intermediary = false;
            if (!"official".equals(rawNamespace)
                || !"fabric-runtime:26.2:official".equals(runtimeNamespace)) {
                throw new IllegalArgumentException(
                    "Fabric 26.2 provider expected its official/Mojmap runtime; detected "
                        + runtimeNamespace + " (raw=" + rawNamespace + ')');
            }
        } else {
            throw new IllegalArgumentException(
                "the Fabric Mojmap provider currently supports 1.21.4 and 26.2; requested " + version);
        }
        if (!"mojmap".equals(sourceNamespace) && !"yarn".equals(sourceNamespace)) {
            throw new IllegalArgumentException(
                "Fabric source namespace is not implemented: " + sourceNamespace);
        }
        if ("yarn".equals(sourceNamespace) && !intermediary) {
            throw new IllegalArgumentException(
                "Fabric " + version + " has no pinned Yarn profile; use --source-namespace=mojmap");
        }

        MojangProvider.Resolution official = MojangProvider.resolveOfficial(
            version, side, cache, offline, refresh, verbose);
        ArtifactCache.Resolved intermediaryArtifact = null;
        NameMappings intermediaryMappings = null;
        if (intermediary) {
            intermediaryArtifact = cache.fetch(
                "fabric",
                "intermediary/" + version,
                new URL("https://maven.fabricmc.net/net/fabricmc/intermediary/" + version
                    + "/intermediary-" + version + ".jar"),
                "SHA-256",
                INTERMEDIARY_1_21_4_SHA256,
                ArtifactCache.MAX_METADATA_BYTES,
                offline,
                refresh);
            intermediaryMappings = NameMappings.parseTinyV1(readMapping(intermediaryArtifact.file));
            if (intermediaryMappings.classCount() == 0 || intermediaryMappings.methodCount() == 0) {
                throw new IOException("Fabric Intermediary mappings contain no classes or methods for " + version);
            }
        }

        if ("yarn".equals(sourceNamespace)) {
            return resolveYarn(
                version, side, loaderVersion, runtimeNamespace, rawNamespace,
                official, intermediaryArtifact, intermediaryMappings,
                materializedGameArtifact(target),
                cache, offline, refresh, verbose);
        }

        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        stages.add(new MappedSourceProvider.Stage(
            "mojmap-to-official", official.namedGameJar, official.mappings));
        if (intermediary) {
            stages.add(new MappedSourceProvider.Stage(
                "official-to-intermediary", official.runtimeGameJar, intermediaryMappings));
        }

        Map<String, Object> report = new LinkedHashMap<String, Object>(official.report);
        report.put("provider", "fabric");
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", runtimeNamespace);
        report.put("runtimeNamespaceRaw", rawNamespace);
        report.put("identityProof", "authoritative-fabric-metadata-and-runtime-namespace");
        report.put("mappingPipeline", intermediary
            ? "mojmap->official->intermediary" : "mojmap->official(identity)");
        if (intermediaryArtifact != null) {
            report.put("intermediaryArtifactSha256", intermediaryArtifact.sha256);
            report.put("intermediaryClasses", Integer.valueOf(intermediaryMappings.classCount()));
            report.put("intermediaryFields", Integer.valueOf(intermediaryMappings.fieldCount()));
            report.put("intermediaryMethods", Integer.valueOf(intermediaryMappings.methodCount()));
        }
        return new MappedSourceProvider.Resolution(official.compileClasspath, stages, report);
    }

    private static MappedSourceProvider.Resolution resolveYarn(
        final String version,
        final String side,
        String loaderVersion,
        String runtimeNamespace,
        String rawNamespace,
        final MojangProvider.Resolution official,
        final ArtifactCache.Resolved intermediaryArtifact,
        final NameMappings intermediaryMappings,
        final File targetIntermediaryGameJar,
        ArtifactCache cache,
        boolean offline,
        boolean refresh,
        final boolean verbose) throws Exception {
        final ArtifactCache.Resolved yarnArtifact = cache.fetch(
            "fabric",
            "yarn/" + YARN_1_21_4 + "/v2",
            new URL("https://maven.fabricmc.net/net/fabricmc/yarn/1.21.4+build.8/"
                + "yarn-1.21.4+build.8-v2.jar"),
            "SHA-256",
            YARN_1_21_4_V2_SHA256,
            ArtifactCache.MAX_METADATA_BYTES,
            offline,
            refresh);
        final NameMappings yarnMappings = NameMappings.parseTinyV2(
            readMapping(yarnArtifact.file), "intermediary", "named");
        if (yarnMappings.classCount() == 0 || yarnMappings.methodCount() == 0) {
            throw new IOException("Yarn mappings contain no classes or methods for " + version);
        }

        final File compileInput = targetIntermediaryGameJar == null
            ? official.runtimeGameJar : targetIntermediaryGameJar;
        final String compileInputKind = targetIntermediaryGameJar == null
            ? "generated-official-to-intermediary" : "authenticated-target-intermediary";
        String preparedKey = YARN_ENGINE_VERSION + '\n' + version + '\n' + side + '\n'
            + compileInputKind + '\n' + ArtifactCache.sha256(compileInput) + '\n'
            + intermediaryArtifact.sha256 + '\n' + yarnArtifact.sha256;
        final File yarnGameJar = cache.prepared(preparedKey, new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                if (verbose) {
                    System.err.println("[mcrepl] generating Yarn " + side
                        + " compile JAR for " + version + " using " + YARN_1_21_4);
                }
                if (targetIntermediaryGameJar != null) {
                    MojangProvider.remapJar(
                        targetIntermediaryGameJar,
                        output,
                        yarnMappings.namedToObfuscated(
                            ClassHierarchy.fromJar(targetIntermediaryGameJar)));
                } else {
                    File intermediaryJar = File.createTempFile(
                        "mcrepl-intermediary-", ".jar", output.getParentFile());
                    try {
                        MojangProvider.remapJar(
                            official.runtimeGameJar,
                            intermediaryJar,
                            intermediaryMappings.namedToObfuscated(
                                ClassHierarchy.fromJar(official.runtimeGameJar)));
                        MojangProvider.remapJar(
                            intermediaryJar,
                            output,
                            yarnMappings.namedToObfuscated(ClassHierarchy.fromJar(intermediaryJar)));
                    } finally {
                        Files.deleteIfExists(intermediaryJar.toPath());
                    }
                }
            }
        });

        List<File> compileClasspath = new ArrayList<File>();
        compileClasspath.add(yarnGameJar);
        compileClasspath.addAll(official.compileClasspath.subList(1, official.compileClasspath.size()));
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        stages.add(new MappedSourceProvider.Stage(
            "yarn-to-intermediary", yarnGameJar, yarnMappings.inverted()));

        Map<String, Object> report = new LinkedHashMap<String, Object>(official.report);
        report.put("provider", "fabric");
        report.put("sourceNamespace", "yarn");
        report.put("loaderVersion", loaderVersion);
        report.put("runtimeNamespace", runtimeNamespace);
        report.put("runtimeNamespaceRaw", rawNamespace);
        report.put("identityProof", "authoritative-fabric-metadata-and-runtime-namespace");
        report.put("mappingPipeline", "yarn->intermediary");
        report.put("mappingVersion", YARN_1_21_4);
        report.put("intermediaryArtifactSha256", intermediaryArtifact.sha256);
        report.put("yarnArtifactSha256", yarnArtifact.sha256);
        report.put("yarnClasses", Integer.valueOf(yarnMappings.classCount()));
        report.put("yarnFields", Integer.valueOf(yarnMappings.fieldCount()));
        report.put("yarnMethods", Integer.valueOf(yarnMappings.methodCount()));
        report.put("yarnCompileInput", compileInputKind);
        report.put("yarnCompileInputSha256", ArtifactCache.sha256(compileInput));
        report.put("compileJar", yarnGameJar.getCanonicalPath());
        report.put("compileJarSha256", ArtifactCache.sha256(yarnGameJar));
        return new MappedSourceProvider.Resolution(compileClasspath, stages, report);
    }

    @SuppressWarnings("unchecked")
    private static File materializedGameArtifact(Map<String, Object> target) throws IOException {
        Object rawArtifacts = target.get("gameArtifacts");
        if (!(rawArtifacts instanceof List)) return null;
        File selected = null;
        for (Object raw : (List<Object>) rawArtifacts) {
            if (!(raw instanceof Map)) continue;
            Map<String, Object> artifact = (Map<String, Object>) raw;
            if (!Boolean.TRUE.equals(artifact.get("materialized"))) continue;
            String path = string(artifact.get("path"));
            if (path == null) continue;
            File candidate = new File(path).getCanonicalFile();
            if (!candidate.isFile()) continue;
            if (selected != null && !selected.equals(candidate)) {
                throw new IllegalArgumentException(
                    "Fabric target exposes multiple materialized game artifacts: "
                        + selected + " and " + candidate);
            }
            selected = candidate;
        }
        return selected;
    }

    private static String readMapping(File artifact) throws Exception {
        ZipFile zip = new ZipFile(artifact);
        try {
            ZipEntry entry = zip.getEntry("mappings/mappings.tiny");
            if (entry == null || entry.isDirectory()) {
                throw new IOException("Fabric mapping artifact has no mappings/mappings.tiny");
            }
            InputStream input = zip.getInputStream(entry);
            try {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if ((long) output.size() > ArtifactCache.MAX_METADATA_BYTES - read) {
                        throw new IOException("Fabric mapping exceeds metadata size limit");
                    }
                    output.write(buffer, 0, read);
                }
                return new String(output.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                input.close();
            }
        } finally {
            zip.close();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String label) {
        if (!(value instanceof Map)) throw new IllegalArgumentException(label + " is absent or invalid");
        return (Map<String, Object>) value;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
