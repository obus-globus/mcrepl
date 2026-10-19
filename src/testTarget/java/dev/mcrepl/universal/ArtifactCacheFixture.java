package dev.mcrepl.universal;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.Properties;

/** Cache regression for upstream-hash reads and prepared-output integrity regeneration. */
public final class ArtifactCacheFixture {
    private ArtifactCacheFixture() {}

    public static void main(String[] arguments) throws Exception {
        Path root = Files.createTempDirectory("mcrepl-cache-fixture-");
        try {
            ArtifactCache cache = new ArtifactCache(root.toFile());
            verifyUpstreamHashCannotBeRepointed(root, cache);
            verifyPreparedCorruptionRegenerates(root, cache);
            verifyCorruptObjectIsRepublished(root, cache);
            System.out.println("artifact cache fixture passed");
        } finally {
            deleteTree(root);
        }
    }

    private static void verifyUpstreamHashCannotBeRepointed(Path root, ArtifactCache cache)
        throws Exception {
        byte[] expected = "expected artifact".getBytes(StandardCharsets.UTF_8);
        byte[] substituted = "substituted cache object".getBytes(StandardCharsets.UTF_8);
        String objectHash = hash("SHA-256", substituted);
        Files.write(root.resolve("objects").resolve(objectHash), substituted);

        String provider = "fixture";
        String logical = "upstream";
        Path refDirectory = root.resolve("refs").resolve(provider);
        Files.createDirectories(refDirectory);
        Properties properties = new Properties();
        properties.setProperty("provider", provider);
        properties.setProperty("logicalId", logical);
        properties.setProperty("url", "https://example.invalid/artifact");
        properties.setProperty("sha256", objectHash);
        properties.setProperty("size", Integer.toString(substituted.length));
        properties.setProperty("upstreamAlgorithm", "SHA-1");
        properties.setProperty("upstreamHash", hash("SHA-1", expected));
        File ref = refDirectory.resolve(hash("SHA-256", (provider + '\n' + logical)
            .getBytes(StandardCharsets.UTF_8)) + ".properties").toFile();
        FileOutputStream output = new FileOutputStream(ref);
        try {
            properties.store(output, "maliciously repointed fixture ref");
        } finally {
            output.close();
        }
        try {
            cache.fetch(provider, logical, new URL("https://example.invalid/artifact"),
                "SHA-1", hash("SHA-1", expected), 1024L, true, false);
            throw new AssertionError("repointed ref bypassed the upstream hash");
        } catch (java.io.IOException expectedFailure) {
            // Expected: object bytes do not have the upstream SHA-1.
        }
    }

    private static void verifyPreparedCorruptionRegenerates(Path root, ArtifactCache cache)
        throws Exception {
        final int[] builds = {0};
        ArtifactCache.PreparedBuilder builder = new ArtifactCache.PreparedBuilder() {
            @Override
            public void build(File output) throws Exception {
                builds[0]++;
                Files.write(output.toPath(), ("prepared-" + builds[0]).getBytes(StandardCharsets.UTF_8));
            }
        };
        File first = cache.prepared("fixture-key", builder);
        first.setWritable(true);
        Files.write(first.toPath(), "corrupt".getBytes(StandardCharsets.UTF_8));
        File second = cache.prepared("fixture-key", builder);
        if (builds[0] != 2 || !"prepared-2".equals(
            new String(Files.readAllBytes(second.toPath()), StandardCharsets.UTF_8))) {
            throw new AssertionError("corrupt prepared output was not regenerated");
        }
    }

    /** A corrupted shared object is a cache miss for its ref and is replaced by verified bytes. */
    private static void verifyCorruptObjectIsRepublished(Path root, ArtifactCache cache)
        throws Exception {
        byte[] content = "shared verified object".getBytes(StandardCharsets.UTF_8);
        String objectHash = hash("SHA-256", content);
        Path object = root.resolve("objects").resolve(objectHash);
        Files.write(object, "corrupted bytes of other size".getBytes(StandardCharsets.UTF_8));

        String provider = "fixture";
        String logical = "corrupted";
        Properties properties = new Properties();
        properties.setProperty("url", "https://example.invalid/corrupted");
        properties.setProperty("sha256", objectHash);
        properties.setProperty("size", Integer.toString(content.length));
        properties.setProperty("upstreamAlgorithm", "SHA-1");
        properties.setProperty("upstreamHash", hash("SHA-1", content));
        FileOutputStream output = new FileOutputStream(root.resolve("refs").resolve(provider)
            .resolve(hash("SHA-256", (provider + '\n' + logical).getBytes(StandardCharsets.UTF_8))
                + ".properties").toFile());
        try {
            properties.store(output, "ref to a corrupted object");
        } finally {
            output.close();
        }
        try {
            cache.fetch(provider, logical, new URL("https://example.invalid/corrupted"),
                "SHA-1", hash("SHA-1", content), 1024L, true, false);
            throw new AssertionError("corrupted object satisfied an offline fetch");
        } catch (java.io.IOException expected) {
            if (!expected.getMessage().contains("failed verification")) throw expected;
        }

        File imported = cache.importStream(new java.io.ByteArrayInputStream(content), 1024L);
        if (!imported.toPath().equals(object)
            || !java.util.Arrays.equals(content, Files.readAllBytes(object))) {
            throw new AssertionError("corrupted object was not republished");
        }
        if (!cache.fetch(provider, logical, new URL("https://example.invalid/corrupted"),
            "SHA-1", hash("SHA-1", content), 1024L, true, false).file.toPath().equals(object)) {
            throw new AssertionError("republished object did not satisfy its ref");
        }
    }

    private static String hash(String algorithm, byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance(algorithm).digest(bytes);
        StringBuilder result = new StringBuilder(digest.length * 2);
        for (byte value : digest) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static void deleteTree(Path root) throws Exception {
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                throws java.io.IOException {
                file.toFile().setWritable(true);
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, java.io.IOException failure)
                throws java.io.IOException {
                if (failure != null) throw failure;
                Files.deleteIfExists(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
