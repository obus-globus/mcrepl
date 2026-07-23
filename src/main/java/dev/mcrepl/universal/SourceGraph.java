package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic source and resource graph rooted at one ordinary REPL entry file.
 *
 * <p>{@code Example.java} remains the complete minimal form. When present,
 * Java files below {@code Example/src} and files below
 * {@code Example/resources} are discovered automatically.
 */
final class SourceGraph {
    static final int MAX_SOURCE_FILES = 4096;
    static final int MAX_RESOURCE_FILES = 8192;
    static final int MAX_SOURCE_FILE_BYTES = 2 * 1024 * 1024;
    static final int MAX_RESOURCE_FILE_BYTES = 16 * 1024 * 1024;
    static final long MAX_TOTAL_SOURCE_BYTES = 32L * 1024L * 1024L;
    static final long MAX_TOTAL_RESOURCE_BYTES = 64L * 1024L * 1024L;

    final File entryFile;
    final List<SourceUnit> sources;
    final Map<String, byte[]> resources;
    final String sha256;

    private SourceGraph(
        File entryFile,
        List<SourceUnit> sources,
        Map<String, byte[]> resources,
        String sha256) {
        this.entryFile = entryFile;
        this.sources = Collections.unmodifiableList(new ArrayList<SourceUnit>(sources));
        this.resources = immutableBytes(resources);
        this.sha256 = sha256;
    }

    static SourceGraph discover(File requestedEntry) throws IOException {
        File entry = requestedEntry.getCanonicalFile();
        if (!entry.isFile() || !entry.getName().endsWith(".java")) {
            throw new IllegalArgumentException("source is not a .java file: " + entry);
        }
        rejectSymbolicLink(requestedEntry.toPath(), "entry source");

        String base = entry.getName().substring(0, entry.getName().length() - ".java".length());
        Path sidecar = entry.toPath().resolveSibling(base);
        Path sourceRoot = sidecar.resolve("src");
        Path resourceRoot = sidecar.resolve("resources");

        List<SourceUnit> sources = new ArrayList<SourceUnit>();
        byte[] entryBytes = readBounded(entry.toPath(), MAX_SOURCE_FILE_BYTES, "source");
        sources.add(new SourceUnit("entry/" + entry.getName(), entryBytes, true));

        if (Files.exists(sidecar)) {
            rejectSymbolicLink(sidecar, "sidecar directory");
            if (!Files.isDirectory(sidecar)) {
                throw new IllegalArgumentException("REPL sidecar path is not a directory: " + sidecar);
            }
        }
        if (Files.exists(sourceRoot)) {
            collectSources(sourceRoot, sources);
        }
        Map<String, byte[]> resources = new LinkedHashMap<String, byte[]>();
        if (Files.exists(resourceRoot)) {
            collectResources(resourceRoot, resources);
        }

        Collections.sort(sources, new Comparator<SourceUnit>() {
            @Override
            public int compare(SourceUnit left, SourceUnit right) {
                return left.path.compareTo(right.path);
            }
        });
        validateSourceGraph(sources);
        return new SourceGraph(entry, sources, resources, hash(sources, resources));
    }

    Materialized materialize(Path root) throws IOException {
        Files.createDirectories(root);
        List<File> files = new ArrayList<File>(sources.size());
        File entry = null;
        for (SourceUnit source : sources) {
            Path output = root.resolve(source.path.replace('/', File.separatorChar));
            Files.createDirectories(output.getParent());
            Files.write(output, source.bytes);
            File file = output.toFile();
            files.add(file);
            if (source.entry) entry = file;
        }
        if (entry == null) throw new IllegalStateException("source graph has no entry source");
        return new Materialized(entry, Collections.unmodifiableList(files));
    }

    private static void collectSources(final Path root, final List<SourceUnit> output)
        throws IOException {
        walk(root, new FileCollector() {
            @Override
            public void accept(Path file, String path, BasicFileAttributes attributes) throws IOException {
                if (!path.endsWith(".java")) return;
                byte[] bytes = readBounded(file, MAX_SOURCE_FILE_BYTES, "source");
                output.add(new SourceUnit("src/" + path, bytes, false));
                if (output.size() > MAX_SOURCE_FILES) {
                    throw new IllegalArgumentException(
                        "REPL source graph exceeds " + MAX_SOURCE_FILES + " Java files");
                }
            }
        });
    }

    private static void collectResources(final Path root, final Map<String, byte[]> output)
        throws IOException {
        walk(root, new FileCollector() {
            @Override
            public void accept(Path file, String path, BasicFileAttributes attributes) throws IOException {
                validateLogicalPath(path, "resource");
                byte[] bytes = readBounded(file, MAX_RESOURCE_FILE_BYTES, "resource");
                if (output.put(path, bytes) != null) {
                    throw new IllegalArgumentException("duplicate REPL resource: " + path);
                }
                if (output.size() > MAX_RESOURCE_FILES) {
                    throw new IllegalArgumentException(
                        "REPL source graph exceeds " + MAX_RESOURCE_FILES + " resources");
                }
            }
        });
        sortMap(output);
        validateCaseFolded(output.keySet(), "resource");
        long total = 0L;
        for (byte[] bytes : output.values()) {
            total += bytes.length;
            if (total > MAX_TOTAL_RESOURCE_BYTES) {
                throw new IllegalArgumentException(
                    "REPL resources exceed " + MAX_TOTAL_RESOURCE_BYTES + " bytes");
            }
        }
    }

    private static void walk(final Path root, final FileCollector collector) throws IOException {
        rejectSymbolicLink(root, "REPL directory");
        if (!Files.isDirectory(root)) {
            throw new IllegalArgumentException("REPL path is not a directory: " + root);
        }
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                if (attributes.isSymbolicLink()) {
                    throw new IllegalArgumentException(
                        "symbolic links are not allowed in REPL source graphs: " + directory);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                if (attributes.isSymbolicLink()) {
                    throw new IllegalArgumentException(
                        "symbolic links are not allowed in REPL source graphs: " + file);
                }
                if (!attributes.isRegularFile()) {
                    throw new IllegalArgumentException(
                        "only regular files are allowed in REPL source graphs: " + file);
                }
                String path = normalize(root.relativize(file));
                validateLogicalPath(path, "REPL");
                collector.accept(file, path, attributes);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void validateSourceGraph(List<SourceUnit> sources) {
        if (sources.size() > MAX_SOURCE_FILES) {
            throw new IllegalArgumentException(
                "REPL source graph exceeds " + MAX_SOURCE_FILES + " Java files");
        }
        Set<String> paths = new HashSet<String>();
        long total = 0L;
        for (SourceUnit source : sources) {
            validateLogicalPath(source.path, "source");
            String folded = source.path.toLowerCase(Locale.ROOT);
            if (!paths.add(folded)) {
                throw new IllegalArgumentException(
                    "case-insensitive REPL source path collision: " + source.path);
            }
            total += source.bytes.length;
            if (total > MAX_TOTAL_SOURCE_BYTES) {
                throw new IllegalArgumentException(
                    "REPL sources exceed " + MAX_TOTAL_SOURCE_BYTES + " bytes");
            }
        }
    }

    private static void validateCaseFolded(Iterable<String> paths, String kind) {
        Set<String> folded = new HashSet<String>();
        for (String path : paths) {
            if (!folded.add(path.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException(
                    "case-insensitive REPL " + kind + " path collision: " + path);
            }
        }
    }

    private static byte[] readBounded(Path file, int maximum, String kind) throws IOException {
        long size = Files.size(file);
        if (size > maximum) {
            throw new IllegalArgumentException(
                "REPL " + kind + " exceeds " + maximum + " bytes: " + file);
        }
        byte[] bytes = Files.readAllBytes(file);
        if (bytes.length > maximum) {
            throw new IllegalArgumentException(
                "REPL " + kind + " exceeds " + maximum + " bytes: " + file);
        }
        return bytes;
    }

    private static String normalize(Path relative) {
        return relative.toString().replace(File.separatorChar, '/');
    }

    static void validateLogicalPath(String path, String kind) {
        if (path == null || path.isEmpty() || path.startsWith("/") || path.endsWith("/")
            || path.length() > 4096 || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("invalid " + kind + " path: " + path);
        }
        String[] parts = path.split("/", -1);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                throw new IllegalArgumentException("invalid " + kind + " path: " + path);
            }
        }
    }

    private static void rejectSymbolicLink(Path path, String kind) {
        if (Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException(
                "symbolic links are not allowed for the REPL " + kind + ": " + path);
        }
    }

    private static String hash(List<SourceUnit> sources, Map<String, byte[]> resources) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (SourceUnit source : sources) {
                update(digest, "source", source.path, source.bytes);
            }
            for (Map.Entry<String, byte[]> resource : resources.entrySet()) {
                update(digest, "resource", resource.getKey(), resource.getValue());
            }
            byte[] bytes = digest.digest();
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) {
                result.append(String.format(Locale.ROOT, "%02x", Integer.valueOf(value & 0xff)));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void update(MessageDigest digest, String kind, String path, byte[] bytes) {
        byte[] kindBytes = kind.getBytes(StandardCharsets.UTF_8);
        byte[] pathBytes = path.getBytes(StandardCharsets.UTF_8);
        updateInt(digest, kindBytes.length);
        digest.update(kindBytes);
        updateInt(digest, pathBytes.length);
        digest.update(pathBytes);
        updateInt(digest, bytes.length);
        digest.update(bytes);
    }

    private static void updateInt(MessageDigest digest, int value) {
        digest.update((byte) (value >>> 24));
        digest.update((byte) (value >>> 16));
        digest.update((byte) (value >>> 8));
        digest.update((byte) value);
    }

    private static Map<String, byte[]> immutableBytes(Map<String, byte[]> input) {
        Map<String, byte[]> result = new LinkedHashMap<String, byte[]>();
        for (Map.Entry<String, byte[]> entry : input.entrySet()) {
            result.put(entry.getKey(), entry.getValue().clone());
        }
        return Collections.unmodifiableMap(result);
    }

    private static void sortMap(Map<String, byte[]> map) {
        List<Map.Entry<String, byte[]>> entries =
            new ArrayList<Map.Entry<String, byte[]>>(map.entrySet());
        Collections.sort(entries, new Comparator<Map.Entry<String, byte[]>>() {
            @Override
            public int compare(Map.Entry<String, byte[]> left, Map.Entry<String, byte[]> right) {
                return left.getKey().compareTo(right.getKey());
            }
        });
        map.clear();
        for (Map.Entry<String, byte[]> entry : entries) map.put(entry.getKey(), entry.getValue());
    }

    static final class SourceUnit {
        final String path;
        final byte[] bytes;
        final boolean entry;

        SourceUnit(String path, byte[] bytes, boolean entry) {
            this.path = path;
            this.bytes = bytes.clone();
            this.entry = entry;
        }
    }

    static final class Materialized {
        final File entryFile;
        final List<File> sourceFiles;

        Materialized(File entryFile, List<File> sourceFiles) {
            this.entryFile = entryFile;
            this.sourceFiles = sourceFiles;
        }
    }

    private interface FileCollector {
        void accept(Path file, String path, BasicFileAttributes attributes) throws IOException;
    }
}
