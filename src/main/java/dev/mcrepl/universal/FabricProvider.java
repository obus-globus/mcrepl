package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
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

    private FabricProvider() {}

    static MappedSourceProvider.Resolution resolve(
        Map<String, Object> targetInfo,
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

        MojangProvider.Resolution official = MojangProvider.resolveOfficial(
            version, side, cache, offline, refresh, verbose);
        List<MappedSourceProvider.Stage> stages = new ArrayList<MappedSourceProvider.Stage>();
        stages.add(new MappedSourceProvider.Stage(
            "mojmap-to-official", official.namedGameJar, official.mappings));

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
            intermediaryMappings = readIntermediary(intermediaryArtifact.file);
            if (intermediaryMappings.classCount() == 0 || intermediaryMappings.methodCount() == 0) {
                throw new IOException("Fabric Intermediary mappings contain no classes or methods for " + version);
            }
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

    private static NameMappings readIntermediary(File artifact) throws Exception {
        ZipFile zip = new ZipFile(artifact);
        try {
            ZipEntry entry = zip.getEntry("mappings/mappings.tiny");
            if (entry == null || entry.isDirectory()) {
                throw new IOException("Fabric Intermediary artifact has no mappings/mappings.tiny");
            }
            InputStream input = zip.getInputStream(entry);
            try {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if ((long) output.size() > ArtifactCache.MAX_METADATA_BYTES - read) {
                        throw new IOException("Fabric Intermediary mapping exceeds metadata size limit");
                    }
                    output.write(buffer, 0, read);
                }
                return NameMappings.parseTinyV1(
                    new String(output.toByteArray(), StandardCharsets.UTF_8));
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
