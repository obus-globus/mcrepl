package dev.mcrepl.universal;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Strict, path-backed compatibility snapshot for instance-attached compilation. */
final class AttachedTargetSnapshot {
    private static final int SCHEMA = 1;
    private static final int MAX_CLASSPATH_ENTRIES = 4096;
    private static final int MAX_DIRECTORY_CLASSES = 1_000_000;

    private AttachedTargetSnapshot() {}

    @SuppressWarnings("unchecked")
    static Snapshot capture(
        Map<String, Object> info,
        List<File> userClasspath,
        ArtifactCache cache) throws Exception {
        Object rawTarget = info.get("target");
        if (!(rawTarget instanceof Map)) throw new IllegalArgumentException("target identity is absent or invalid");
        Map<String, Object> target = (Map<String, Object>) rawTarget;
        List<File> targetClasspath = new ArrayList<File>();
        List<String> skipped = new ArrayList<String>();
        Object rawOrigins = target.get("compileOrigins");
        if (rawOrigins instanceof List) {
            for (Object rawOrigin : (List<Object>) rawOrigins) {
                if (!(rawOrigin instanceof Map)) continue;
                Map<String, Object> origin = (Map<String, Object>) rawOrigin;
                String kind = string(origin.get("kind"));
                String path = string(origin.get("path"));
                if (("file".equals(kind) || "directory".equals(kind))
                    && Boolean.TRUE.equals(origin.get("materialized")) && path != null) {
                    targetClasspath.add(new File(path).getCanonicalFile());
                } else {
                    String identifier = string(origin.get("identifier"));
                    if (identifier != null) skipped.add(kind + ":" + identifier);
                }
            }
        }
        targetClasspath = unique(targetClasspath);
        List<File> users = unique(userClasspath);
        List<File> all = new ArrayList<File>(targetClasspath);
        for (File user : users) if (!all.contains(user)) all.add(user);
        if (all.size() > MAX_CLASSPATH_ENTRIES) {
            throw new IllegalArgumentException("attached classpath has more than "
                + MAX_CLASSPATH_ENTRIES + " entries");
        }

        Map<String, Object> identity = new LinkedHashMap<String, Object>();
        put(identity, "minecraftVersion", target.get("minecraftVersion"));
        put(identity, "minecraftVersionConfidence", target.get("minecraftVersionConfidence"));
        put(identity, "loader", target.get("loader"));
        put(identity, "loaderVersion", target.get("loaderVersion"));
        put(identity, "distributionSide", target.get("distributionSide"));
        put(identity, "runtimeNamespace", target.get("runtimeNamespace"));
        put(identity, "runtimeNamespaceRaw", target.get("runtimeNamespaceRaw"));
        put(identity, "javaFeature", info.get("javaFeature"));

        List<Object> entries = new ArrayList<Object>();
        for (int index = 0; index < all.size(); index++) {
            File path = all.get(index);
            EntryFingerprint fingerprint = fingerprint(path);
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("order", Integer.valueOf(index));
            row.put("origin", index < targetClasspath.size() ? "target" : "user");
            row.put("kind", fingerprint.directory ? "directory" : "file");
            row.put("path", path.getCanonicalPath());
            row.put("size", Long.valueOf(fingerprint.size));
            row.put("lastModified", Long.valueOf(path.lastModified()));
            row.put("sha256", fingerprint.sha256);
            entries.add(row);
        }

        Map<String, Object> keyed = new LinkedHashMap<String, Object>();
        keyed.put("schema", Integer.valueOf(SCHEMA));
        keyed.put("target", identity);
        keyed.put("classpath", entries);
        String key = sha256(Json.encode(keyed).getBytes(StandardCharsets.UTF_8));
        Map<String, Object> document = new LinkedHashMap<String, Object>(keyed);
        document.put("abiKey", key);
        document.put("skippedOrigins", skipped);
        byte[] json = Json.encode(document).getBytes(StandardCharsets.UTF_8);

        File directory = new File(cache.root(), "targets").getCanonicalFile();
        if (!directory.toPath().startsWith(cache.root().toPath())) {
            throw new IOException("target snapshot directory escapes cache root");
        }
        Files.createDirectories(directory.toPath());
        File output = new File(directory, key + ".json").getCanonicalFile();
        writeAtomically(output.toPath(), json);
        return new Snapshot(
            key, output,
            Collections.unmodifiableList(targetClasspath),
            Collections.unmodifiableList(users),
            Collections.unmodifiableList(all),
            Collections.unmodifiableList(skipped));
    }

    @SuppressWarnings("unchecked")
    static Snapshot load(File supplied) throws Exception {
        File file = supplied.getCanonicalFile();
        if (!file.isFile()) throw new IllegalArgumentException("target snapshot not found: " + file);
        Map<String, Object> document = Json.decodeObject(
            new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        if (number(document.get("schema"), "snapshot schema") != SCHEMA) {
            throw new IllegalArgumentException("unsupported target snapshot schema " + document.get("schema"));
        }
        String expectedKey = string(document.get("abiKey"));
        if (!lowerHex(expectedKey, 64)) throw new IllegalArgumentException("target snapshot ABI key is invalid");
        Object rawTarget = document.get("target");
        Object rawClasspath = document.get("classpath");
        if (!(rawTarget instanceof Map) || !(rawClasspath instanceof List)) {
            throw new IllegalArgumentException("target snapshot identity or classpath is invalid");
        }
        Map<String, Object> keyed = new LinkedHashMap<String, Object>();
        keyed.put("schema", Integer.valueOf(SCHEMA));
        keyed.put("target", rawTarget);
        keyed.put("classpath", rawClasspath);
        String actualKey = sha256(Json.encode(keyed).getBytes(StandardCharsets.UTF_8));
        if (!expectedKey.equals(actualKey)) throw new IllegalArgumentException("target snapshot ABI key mismatch");

        List<File> target = new ArrayList<File>();
        List<File> user = new ArrayList<File>();
        List<File> all = new ArrayList<File>();
        int expectedOrder = 0;
        for (Object raw : (List<Object>) rawClasspath) {
            if (!(raw instanceof Map)) throw new IllegalArgumentException("target snapshot classpath row is invalid");
            Map<String, Object> row = (Map<String, Object>) raw;
            if (number(row.get("order"), "classpath order") != expectedOrder++) {
                throw new IllegalArgumentException("target snapshot classpath order is invalid");
            }
            File path = new File(required(row, "path")).getCanonicalFile();
            String kind = required(row, "kind");
            String expectedHash = required(row, "sha256");
            long expectedSize = longNumber(row.get("size"), "classpath size");
            EntryFingerprint observed = fingerprint(path);
            if (!"directory".equals(kind) && !"file".equals(kind)) {
                throw new IllegalArgumentException("target snapshot classpath kind is invalid: " + kind);
            }
            if (observed.directory != "directory".equals(kind)
                || observed.size != expectedSize || !observed.sha256.equals(expectedHash)) {
                throw new IllegalArgumentException("stale target snapshot classpath entry: " + path);
            }
            all.add(path);
            String origin = required(row, "origin");
            if ("target".equals(origin)) target.add(path);
            else if ("user".equals(origin)) user.add(path);
            else throw new IllegalArgumentException("target snapshot classpath origin is invalid: " + origin);
        }
        List<String> skipped = new ArrayList<String>();
        Object rawSkipped = document.get("skippedOrigins");
        if (rawSkipped instanceof List) {
            for (Object item : (List<Object>) rawSkipped) skipped.add(String.valueOf(item));
        }
        return new Snapshot(
            expectedKey, file,
            Collections.unmodifiableList(target),
            Collections.unmodifiableList(user),
            Collections.unmodifiableList(all),
            Collections.unmodifiableList(skipped));
    }

    private static EntryFingerprint fingerprint(File supplied) throws Exception {
        final File file = supplied.getCanonicalFile();
        if (Files.isSymbolicLink(file.toPath())) {
            throw new IOException("classpath entry is a symbolic link: " + file);
        }
        if (file.isFile()) return new EntryFingerprint(false, file.length(), ArtifactCache.sha256(file));
        if (!file.isDirectory()) throw new IOException("classpath entry does not exist: " + file);
        final MessageDigest digest = MessageDigest.getInstance("SHA-256");
        final Path root = file.toPath();
        final List<Path> classes = new ArrayList<Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
                throws IOException {
                if (attributes.isSymbolicLink()) {
                    throw new IOException("classpath directory contains symbolic link: " + directory);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                if (attributes.isSymbolicLink()) {
                    throw new IOException("classpath directory contains symbolic link: " + path);
                }
                if (path.getFileName().toString().endsWith(".class")) classes.add(path);
                if (classes.size() > MAX_DIRECTORY_CLASSES) {
                    throw new IOException("classpath directory has too many class files: " + file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(classes, new Comparator<Path>() {
            @Override
            public int compare(Path left, Path right) {
                return root.relativize(left).toString().compareTo(root.relativize(right).toString());
            }
        });
        long size = 0L;
        for (Path path : classes) {
            byte[] name = root.relativize(path).toString().replace(File.separatorChar, '/')
                .getBytes(StandardCharsets.UTF_8);
            digest.update(name);
            digest.update((byte) 0);
            InputStream input = new BufferedInputStream(new FileInputStream(path.toFile()));
            try {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                    size += read;
                }
            } finally {
                input.close();
            }
        }
        return new EntryFingerprint(true, size, hex(digest.digest()));
    }

    private static List<File> unique(List<File> supplied) throws IOException {
        List<File> result = new ArrayList<File>();
        Set<String> seen = new LinkedHashSet<String>();
        for (File raw : supplied) {
            File file = raw.getCanonicalFile();
            if (seen.add(file.getPath())) result.add(file);
        }
        return result;
    }

    private static void writeAtomically(Path output, byte[] bytes) throws IOException {
        Path temporary = Files.createTempFile(output.getParent(), output.getFileName().toString() + '-', ".tmp");
        boolean moved = false;
        try {
            Files.write(temporary, bytes);
            try {
                Files.move(temporary, output,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) Files.deleteIfExists(temporary);
        }
    }

    private static void put(Map<String, Object> result, String name, Object value) {
        if (value != null) result.put(name, value);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return result.toString();
    }

    private static boolean lowerHex(String value, int size) {
        return value != null && value.length() == size && value.matches("[0-9a-f]+");
    }

    private static String required(Map<String, Object> row, String name) {
        String value = string(row.get(name));
        if (value == null || value.isEmpty()) throw new IllegalArgumentException(name + " is absent or invalid");
        return value;
    }

    private static String string(Object value) {
        return value instanceof String ? (String) value : null;
    }

    private static int number(Object value, String label) {
        long result = longNumber(value, label);
        if (result < Integer.MIN_VALUE || result > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(label + " is outside integer range");
        }
        return (int) result;
    }

    private static long longNumber(Object value, String label) {
        if (!(value instanceof Number)) throw new IllegalArgumentException(label + " is absent or invalid");
        return ((Number) value).longValue();
    }

    static final class Snapshot {
        final String abiKey;
        final File file;
        final List<File> targetClasspath;
        final List<File> userClasspath;
        final List<File> classpath;
        final List<String> skippedOrigins;

        Snapshot(
            String abiKey,
            File file,
            List<File> targetClasspath,
            List<File> userClasspath,
            List<File> classpath,
            List<String> skippedOrigins) {
            this.abiKey = abiKey;
            this.file = file;
            this.targetClasspath = targetClasspath;
            this.userClasspath = userClasspath;
            this.classpath = classpath;
            this.skippedOrigins = skippedOrigins;
        }
    }

    private static final class EntryFingerprint {
        final boolean directory;
        final long size;
        final String sha256;

        EntryFingerprint(boolean directory, long size, String sha256) {
            this.directory = directory;
            this.size = size;
            this.sha256 = sha256;
        }
    }
}
