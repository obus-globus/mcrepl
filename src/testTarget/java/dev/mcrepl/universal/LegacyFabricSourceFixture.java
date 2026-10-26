package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Live proof that each pinned upstream Tiny source is exactly the mappings file inside the pinned
 * Legacy Fabric intermediary JAR, so the Maven fallback yields the same bridge as the JAR.
 */
public final class LegacyFabricSourceFixture {
    private LegacyFabricSourceFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected cache directory");
        ArtifactCache cache = new ArtifactCache(new File(arguments[0]));
        List<String> failures = new ArrayList<String>();
        for (String version : LegacyFabricProvider.versions()) {
            String pinned = LegacyFabricProvider.intermediaryTinySha256(version);
            try {
                LegacyFabricProvider.intermediarySource(version, cache, false, false);
            } catch (Exception failure) {
                failures.add(version + " upstream source: " + failure.getMessage());
            }
            try {
                // The fetch verifies the JAR pin; its embedded Tiny must match the source pin.
                ArtifactCache.Resolved jar = cache.fetch(
                    "legacy-fabric", "intermediary/" + version,
                    LegacyFabricProvider.intermediaryJar(version),
                    "SHA-256", LegacyFabricProvider.intermediaryJarSha256(version),
                    ArtifactCache.MAX_METADATA_BYTES, false, false);
                String embedded = LocalFiles.sha256(
                    MappingArtifacts.readBytes(jar.file, "mappings/mappings.tiny", "Legacy Fabric"));
                if (!pinned.equals(embedded)) {
                    failures.add(version + " JAR Tiny sha256=" + embedded + " differs from source pin " + pinned);
                }
            } catch (Exception failure) {
                failures.add(version + " Maven JAR: " + failure.getMessage());
            }
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("Legacy Fabric intermediary sources unproven:\n  "
                + String.join("\n  ", failures));
        }
        System.out.println("PASS: Legacy Fabric upstream Tiny sources match the published JARs ("
            + LegacyFabricProvider.versions().size() + " versions)");
    }
}
