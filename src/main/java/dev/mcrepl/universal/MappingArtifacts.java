package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.tukaani.xz.LZMAInputStream;

/** Small, loader-neutral helpers for authenticated game and mapping artifacts. */
final class MappingArtifacts {
    private MappingArtifacts() {}

    @SuppressWarnings("unchecked")
    static File materializedGameArtifact(Map<String, Object> target, String provider) throws IOException {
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
                    provider + " target exposes multiple materialized game artifacts: "
                        + selected + " and " + candidate);
            }
            selected = candidate;
        }
        return selected;
    }

    static String readTiny(File artifact, String provider) throws Exception {
        return readText(artifact, "mappings/mappings.tiny", provider);
    }

    static String readText(File artifact, String entryName, String provider) throws Exception {
        return new String(readBytes(artifact, entryName, provider), StandardCharsets.UTF_8);
    }

    static byte[] readBytes(File artifact, String entryName, String provider) throws Exception {
        ZipFile zip = new ZipFile(artifact);
        try {
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null || entry.isDirectory()) {
                throw new IOException(provider + " artifact has no " + entryName);
            }
            InputStream input = zip.getInputStream(entry);
            try {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if ((long) output.size() > ArtifactCache.MAX_METADATA_BYTES - read) {
                        throw new IOException(provider + " entry exceeds metadata size limit: " + entryName);
                    }
                    output.write(buffer, 0, read);
                }
                return output.toByteArray();
            } finally {
                input.close();
            }
        } finally {
            zip.close();
        }
    }

    static String decompressLzma(byte[] compressed, String provider) throws IOException {
        InputStream input = new LZMAInputStream(new ByteArrayInputStream(compressed), 64 * 1024);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if ((long) output.size() > ArtifactCache.MAX_METADATA_BYTES - read) {
                    throw new IOException(provider + " LZMA data exceeds metadata size limit");
                }
                output.write(buffer, 0, read);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            input.close();
        }
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
