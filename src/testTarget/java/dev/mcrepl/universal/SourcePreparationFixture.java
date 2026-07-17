package dev.mcrepl.universal;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Plain-JVM regression for JSON, compilation, deterministic archives, and sibling loading. */
public final class SourcePreparationFixture {
    private SourcePreparationFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected RuntimeSourceSnippet.java");
        Path temporary = Files.createTempDirectory("mcrepl-source-fixture-");
        try {
            SourceCompiler.Result compiled = SourceCompiler.compile(
                new File(arguments[0]),
                Collections.<File>emptyList(),
                temporary.resolve("classes").toFile(),
                8,
                Integer.valueOf(8),
                null);
            if (compiled.classes.size() != 3) {
                throw new AssertionError("expected entry, sibling, and nested classes: " + compiled.classes.keySet());
            }
            byte[] first = SubmissionArchive.pack(compiled.classes);
            byte[] second = SubmissionArchive.pack(compiled.classes);
            if (!Arrays.equals(first, second)) throw new AssertionError("submission archive is not deterministic");

            SubmissionArchive.Decoded decoded = SubmissionArchive.decode(first, 8);
            if (!decoded.classes.keySet().equals(compiled.classes.keySet())) {
                throw new AssertionError("decoded classes differ: " + decoded.classes.keySet());
            }
            Class<?> entry = new FixtureLoader(decoded.classes).loadClass("spike.RuntimeSourceSnippet");
            Method run = entry.getMethod("run", Map.class);
            Map<String, Object> context = new LinkedHashMap<String, Object>();
            context.put("executionMode", "fixture");
            Object result = run.invoke(null, context);
            if (!"runtime-source+sibling+nested;mode=fixture".equals(result)) {
                throw new AssertionError("unexpected source execution result: " + result);
            }

            verifyCentralMismatchRejected(first);
            verifyMismatchedClassRejected(compiled.classes.values().iterator().next());
            verifyClasspathConflicts(temporary, compiled.classes.values().iterator().next());
            verifyJson();
            if (SourceCompiler.parseJavacFeature("javac 1.8.0_422") != 8
                || SourceCompiler.parseJavacFeature("javac 25.0.1") != 25) {
                throw new AssertionError("javac version parser failed");
            }
            System.out.println("PASS: source preparation classes=" + decoded.classes.size()
                + " bytes=" + first.length + " result=" + result);
        } finally {
            deleteTree(temporary);
        }
    }

    private static void verifyClasspathConflicts(Path temporary, byte[] classBytes) throws Exception {
        Path first = temporary.resolve("classpath-first/example");
        Path second = temporary.resolve("classpath-second/example");
        Files.createDirectories(first);
        Files.createDirectories(second);
        Files.write(first.resolve("Duplicate.class"), classBytes);
        Files.write(second.resolve("Duplicate.class"), classBytes);
        CompileClasspath.validate(Arrays.asList(first.getParent().toFile(), second.getParent().toFile()));
        byte[] different = classBytes.clone();
        different[different.length - 1] ^= 1;
        Files.write(second.resolve("Duplicate.class"), different);
        try {
            CompileClasspath.validate(Arrays.asList(first.getParent().toFile(), second.getParent().toFile()));
            throw new AssertionError("different duplicate compile classes were accepted");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
        CompileClasspath.validateProviderClasspath(
            Arrays.asList(first.getParent().toFile(), second.getParent().toFile()),
            Collections.<File>emptyList());
        try {
            CompileClasspath.validateProviderClasspath(
                Collections.singletonList(first.getParent().toFile()),
                Collections.singletonList(second.getParent().toFile()));
            throw new AssertionError("user classpath shadowed a provider class");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static void verifyCentralMismatchRejected(byte[] archive) {
        byte[] invalid = archive.clone();
        int central = find(invalid, new byte[] {0x50, 0x4b, 0x01, 0x02});
        if (central < 0) throw new AssertionError("central directory not found");
        invalid[central + 16] ^= 1;
        expectFailure(new Runnable() {
            @Override
            public void run() {
                SubmissionArchive.decode(invalid, 8);
            }
        }, "central/local mismatch");
    }

    private static void verifyMismatchedClassRejected(final byte[] classBytes) {
        expectFailure(new Runnable() {
            @Override
            public void run() {
                SubmissionArchive.single("wrong.Name", classBytes, 8);
            }
        }, "mismatched class name");
    }

    private static void verifyJson() {
        Map<String, Object> source = new LinkedHashMap<String, Object>();
        source.put("text", "line\n\u2603");
        source.put("number", Long.valueOf(25));
        source.put("values", Arrays.<Object>asList(Boolean.TRUE, null, "x"));
        Map<String, Object> decoded = Json.decodeObject(Json.encode(source));
        if (!source.equals(decoded)) throw new AssertionError("JSON round trip failed: " + decoded);
        expectFailure(new Runnable() {
            @Override
            public void run() {
                Json.decodeObject("{\"duplicate\":1,\"duplicate\":2}");
            }
        }, "duplicate JSON key");
    }

    private static void expectFailure(Runnable action, String label) {
        try {
            action.run();
            throw new AssertionError(label + " was accepted");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static int find(byte[] bytes, byte[] pattern) {
        for (int i = 0; i <= bytes.length - pattern.length; i++) {
            boolean match = true;
            for (int j = 0; j < pattern.length; j++) {
                if (bytes[i + j] != pattern[j]) {
                    match = false;
                    break;
                }
            }
            if (match) return i;
        }
        return -1;
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws java.io.IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, java.io.IOException failure)
                throws java.io.IOException {
                if (failure != null) throw failure;
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static final class FixtureLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        FixtureLoader(Map<String, byte[]> classes) {
            super(SourcePreparationFixture.class.getClassLoader());
            this.classes = classes;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null && classes.containsKey(name)) {
                    byte[] bytes = classes.get(name);
                    loaded = defineClass(name, bytes, 0, bytes.length);
                }
                if (loaded == null) loaded = super.loadClass(name, false);
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }
    }
}
