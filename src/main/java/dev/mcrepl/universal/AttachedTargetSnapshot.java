package dev.mcrepl.universal;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strict, path-backed compatibility snapshot for instance-attached compilation.
 *
 * <p>The snapshot record is stored under a name derived from the target identity and the ordered
 * classpath paths, so the next attached compile finds it before hashing anything. A file entry
 * whose size and modification time still match the record reuses its recorded SHA-256; any other
 * entry, and every directory entry, is hashed again.
 */
final class AttachedTargetSnapshot {
    private static final int SCHEMA = 2;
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

        List<Object> located = new ArrayList<Object>();
        for (int index = 0; index < all.size(); index++) {
            located.add((index < targetClasspath.size() ? "target:" : "user:") + all.get(index).getPath());
        }
        Map<String, Object> locator = new LinkedHashMap<String, Object>();
        locator.put("schema", Integer.valueOf(SCHEMA));
        locator.put("target", identity);
        locator.put("classpath", located);
        File directory = new File(cache.root(), "targets").getCanonicalFile();
        if (!directory.toPath().startsWith(cache.root().toPath())) {
            throw new IOException("target snapshot directory escapes cache root");
        }
        File output = new File(directory,
            LocalFiles.sha256(Json.encode(locator).getBytes(StandardCharsets.UTF_8)) + ".json");
        Map<String, Map<String, Object>> recorded = recordedEntries(output);

        List<Object> keyedEntries = new ArrayList<Object>();
        List<Object> storedEntries = new ArrayList<Object>();
        int reused = 0;
        for (int index = 0; index < all.size(); index++) {
            File path = all.get(index);
            long lastModified = path.lastModified();
            EntryFingerprint fingerprint = reusable(recorded.get(path.getPath()), path, lastModified);
            if (fingerprint == null) {
                fingerprint = fingerprint(path);
            } else {
                reused++;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("order", Integer.valueOf(index));
            row.put("origin", index < targetClasspath.size() ? "target" : "user");
            row.put("kind", fingerprint.directory ? "directory" : "file");
            row.put("path", path.getPath());
            row.put("size", Long.valueOf(fingerprint.size));
            row.put("sha256", fingerprint.sha256);
            keyedEntries.add(row);
            Map<String, Object> stored = new LinkedHashMap<String, Object>(row);
            stored.put("lastModified", Long.valueOf(lastModified));
            storedEntries.add(stored);
        }

        // Modification times only validate reuse; the ABI key depends on content alone.
        Map<String, Object> keyed = new LinkedHashMap<String, Object>();
        keyed.put("schema", Integer.valueOf(SCHEMA));
        keyed.put("target", identity);
        keyed.put("classpath", keyedEntries);
        String key = LocalFiles.sha256(Json.encode(keyed).getBytes(StandardCharsets.UTF_8));
        Map<String, Object> document = new LinkedHashMap<String, Object>();
        document.put("schema", Integer.valueOf(SCHEMA));
        document.put("target", identity);
        document.put("classpath", storedEntries);
        document.put("abiKey", key);
        document.put("skippedOrigins", skipped);
        LocalFiles.writeAtomically(output.toPath(), Json.encode(document).getBytes(StandardCharsets.UTF_8));
        return new Snapshot(
            key, output,
            Collections.unmodifiableList(targetClasspath),
            Collections.unmodifiableList(users),
            Collections.unmodifiableList(all),
            Collections.unmodifiableList(skipped),
            reused);
    }

    /** Recorded rows by path; an absent, foreign-schema, or unreadable record simply reuses nothing. */
    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> recordedEntries(File record) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<String, Map<String, Object>>();
        if (!record.isFile()) return result;
        try {
            Map<String, Object> document = Json.decodeObject(
                new String(Files.readAllBytes(record.toPath()), StandardCharsets.UTF_8));
            if (!Integer.valueOf(SCHEMA).equals(intValue(document.get("schema")))) return result;
            Object rows = document.get("classpath");
            if (!(rows instanceof List)) return result;
            for (Object row : (List<Object>) rows) {
                if (row instanceof Map && ((Map<String, Object>) row).get("path") instanceof String) {
                    result.put((String) ((Map<String, Object>) row).get("path"), (Map<String, Object>) row);
                }
            }
        } catch (IOException | IllegalArgumentException unreadable) {
            result.clear();
        }
        return result;
    }

    private static EntryFingerprint reusable(Map<String, Object> row, File path, long lastModified) {
        if (row == null || !path.isFile() || !"file".equals(row.get("kind"))) return null;
        Object size = row.get("size");
        Object modified = row.get("lastModified");
        Object sha256 = row.get("sha256");
        if (!(size instanceof Number) || ((Number) size).longValue() != path.length()) return null;
        if (!(modified instanceof Number) || ((Number) modified).longValue() != lastModified) return null;
        if (!(sha256 instanceof String) || !((String) sha256).matches("[0-9a-f]{64}")) return null;
        return new EntryFingerprint(false, path.length(), (String) sha256);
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
        return new EntryFingerprint(true, size, LocalFiles.hex(digest.digest()));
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

    private static void put(Map<String, Object> result, String name, Object value) {
        if (value != null) result.put(name, value);
    }

    private static String string(Object value) {
        return value instanceof String ? (String) value : null;
    }

    private static Integer intValue(Object value) {
        return value instanceof Number ? Integer.valueOf(((Number) value).intValue()) : null;
    }

    static final class Snapshot {
        final String abiKey;
        final File file;
        final List<File> targetClasspath;
        final List<File> userClasspath;
        final List<File> classpath;
        final List<String> skippedOrigins;
        /** Classpath files whose recorded hash was reused because size and mtime were unchanged. */
        final int reusedEntries;

        Snapshot(
            String abiKey,
            File file,
            List<File> targetClasspath,
            List<File> userClasspath,
            List<File> classpath,
            List<String> skippedOrigins,
            int reusedEntries) {
            this.abiKey = abiKey;
            this.file = file;
            this.targetClasspath = targetClasspath;
            this.userClasspath = userClasspath;
            this.classpath = classpath;
            this.skippedOrigins = skippedOrigins;
            this.reusedEntries = reusedEntries;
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
