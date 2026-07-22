package dev.mcrepl.universal;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Preserves authenticated provider order while rejecting ambiguous user classpath shadows. */
final class CompileClasspath {
    private CompileClasspath() {}

    static void validate(List<File> entries) throws Exception {
        Map<String, Definition> classes = new LinkedHashMap<String, Definition>();
        scan(entries, classes, true);
    }

    static void validateProviderClasspath(List<File> providerEntries, List<File> userEntries)
        throws Exception {
        Map<String, Definition> classes = new LinkedHashMap<String, Definition>();
        scan(providerEntries, classes, false);
        scan(userEntries, classes, true);
    }

    /** Models JVM classpath order: target duplicates are first-wins, user additions may not shadow. */
    static void validateTargetClasspath(List<File> targetEntries, List<File> userEntries)
        throws Exception {
        Map<String, Definition> classes = new LinkedHashMap<String, Definition>();
        scan(targetEntries, classes, false);
        scan(userEntries, classes, true);
    }

    private static void scan(
        List<File> entries,
        Map<String, Definition> classes,
        boolean rejectDifferentDuplicates) throws Exception {
        for (File supplied : entries) {
            File entry = supplied.getCanonicalFile();
            if (entry.isDirectory()) scanDirectory(entry, classes, rejectDifferentDuplicates);
            else if (entry.isFile()) scanArchive(entry, classes, rejectDifferentDuplicates);
            else throw new IOException("compile classpath entry does not exist: " + entry);
        }
    }

    private static void scanArchive(
        File archive,
        Map<String, Definition> classes,
        boolean rejectDifferentDuplicates) throws Exception {
        ZipFile zip = new ZipFile(archive);
        try {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !ordinaryClass(name)) continue;
                InputStream input = zip.getInputStream(entry);
                try {
                    record(classes, name, digest(input), archive + "!/" + name,
                        rejectDifferentDuplicates);
                } finally {
                    input.close();
                }
            }
        } finally {
            zip.close();
        }
    }

    private static void scanDirectory(
        final File root,
        final Map<String, Definition> classes,
        final boolean rejectDifferentDuplicates) throws Exception {
        final Path base = root.toPath();
        try {
            Files.walkFileTree(base, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    String name = base.relativize(file).toString().replace(File.separatorChar, '/');
                    if (!ordinaryClass(name)) return FileVisitResult.CONTINUE;
                    InputStream input = new BufferedInputStream(new FileInputStream(file.toFile()));
                    try {
                        try {
                            record(classes, name, digest(input), file.toString(),
                                rejectDifferentDuplicates);
                        } catch (java.security.NoSuchAlgorithmException impossible) {
                            throw new IOException(impossible);
                        }
                    } finally {
                        input.close();
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (ClasspathConflict conflict) {
            throw conflict;
        }
    }

    private static boolean ordinaryClass(String name) {
        return name.endsWith(".class")
            && !name.equals("module-info.class")
            && !name.startsWith("META-INF/versions/");
    }

    private static String digest(InputStream input) throws IOException, java.security.NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[32 * 1024];
        int read;
        while ((read = input.read(buffer)) >= 0) digest.update(buffer, 0, read);
        StringBuilder result = new StringBuilder(64);
        for (byte value : digest.digest()) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static void record(
        Map<String, Definition> classes,
        String classEntry,
        String sha256,
        String origin,
        boolean rejectDifferentDuplicates) {
        Definition previous = classes.get(classEntry);
        if (previous == null) {
            classes.put(classEntry, new Definition(sha256, origin));
        } else if (!previous.sha256.equals(sha256) && rejectDifferentDuplicates) {
            throw new ClasspathConflict(
                "conflicting compile class " + classEntry + " from " + previous.origin + " and " + origin);
        }
    }

    private static final class Definition {
        final String sha256;
        final String origin;

        Definition(String sha256, String origin) {
            this.sha256 = sha256;
            this.origin = origin;
        }
    }

    private static final class ClasspathConflict extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        ClasspathConflict(String message) {
            super(message);
        }
    }
}
