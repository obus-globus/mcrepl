package dev.mcrepl.universal;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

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
            Class<?> entry = new FixtureLoader(decoded.classes).loadClass("fixture.RuntimeSourceSnippet");
            Method run = entry.getMethod("run", Map.class);
            Map<String, Object> context = new LinkedHashMap<String, Object>();
            context.put("executionMode", "fixture");
            Object result = run.invoke(null, context);
            if (!"runtime-source+sibling+nested;mode=fixture".equals(result)) {
                throw new AssertionError("unexpected source execution result: " + result);
            }

            verifyExternalJavac(new File(arguments[0]), temporary, compiled.classes.keySet());
            verifyCentralMismatchRejected(first);
            verifyMismatchedClassRejected(compiled.classes.values().iterator().next());
            verifyProtectedPackageRejected("net.neoforged.Submitted");
            verifyClasspathConflicts(temporary, compiled.classes.values().iterator().next());
            verifySourceGraphAndResources(temporary);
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

    private static void verifySourceGraphAndResources(Path temporary) throws Exception {
        Path root = temporary.resolve("graph");
        Path entry = root.resolve("GraphRepl.java");
        Path helper = root.resolve("GraphRepl/src/fixture/Helper.java");
        Path resource = root.resolve("GraphRepl/resources/demo/value.txt");
        Files.createDirectories(helper.getParent());
        Files.createDirectories(resource.getParent());
        Files.write(entry, (
            "package fixture;\n"
                + "@dev.mcrepl.api.ReplMode(\"client-main\")\n"
                + "public final class GraphRepl {\n"
                + "  static Class<?>[] mixinApi() { return new Class<?>[] {\n"
                + "    dev.mcrepl.api.mixin.Replace.class,\n"
                + "    dev.mcrepl.api.mixin.ModifyReturn.class,\n"
                + "    dev.mcrepl.api.mixin.Redirect.class }; }\n"
                + "  public static Object run() throws Exception {\n"
                + "    java.io.InputStream in = GraphRepl.class.getClassLoader()"
                + ".getResourceAsStream(\"demo/value.txt\");\n"
                + "    try { return Helper.message() + ':' + in.read(); } finally { in.close(); }\n"
                + "  }\n"
                + "}\n").getBytes(StandardCharsets.UTF_8));
        Files.write(helper, (
            "package fixture;\n"
                + "final class Helper { static String message() { return \"sidecar\"; } }\n")
            .getBytes(StandardCharsets.UTF_8));
        Files.write(resource, new byte[] {'R'});

        SourceGraph graph = SourceGraph.discover(entry.toFile());
        if (graph.sources.size() != 2 || graph.resources.size() != 1) {
            throw new AssertionError("source graph did not discover sidecars: "
                + graph.sources.size() + '/' + graph.resources.size());
        }
        if (!graph.sha256.equals(SourceGraph.discover(entry.toFile()).sha256)) {
            throw new AssertionError("source graph hash is not deterministic");
        }
        SubmissionCompiler.Result prepared = SubmissionCompiler.compile(
            entry.toFile(), null, Collections.<File>emptyList(),
            temporary.resolve("graph-classes").toFile(), 8, Integer.valueOf(8), null, null);
        if (!"client-main".equals(ExecutionModes.declared(prepared.classes.get(prepared.entryClass)))) {
            throw new AssertionError("compiled @ReplMode lane was not read from the entry class");
        }
        byte[] archive = SubmissionArchive.pack(prepared.classes, prepared.resources);
        SubmissionArchive.Decoded decoded = SubmissionArchive.decode(archive, 8);
        if (!Arrays.equals(new byte[] {'R'}, decoded.resources.get("demo/value.txt"))) {
            throw new AssertionError("submission resource did not round trip");
        }
        HttpExecutionService.SubmissionClassLoader loader =
            new HttpExecutionService.SubmissionClassLoader(
                SourcePreparationFixture.class.getClassLoader(),
                decoded.classes,
                decoded.resources);
        if (loader.getResource("demo/value.txt") == null
            || !loader.getResources("demo/value.txt").hasMoreElements()) {
            throw new AssertionError("submission resource URL lookup failed");
        }
        InputStream direct = loader.getResource("demo/value.txt").openStream();
        try {
            if (direct.read() != 'R') throw new AssertionError("submission resource URL contents differ");
        } finally {
            direct.close();
        }
        Class<?> graphEntry = loader.loadSubmitted("fixture.GraphRepl");
        Object result = graphEntry.getMethod("run").invoke(null);
        if (!"sidecar:82".equals(result)) {
            throw new AssertionError("sidecar/resource execution result differs: " + result);
        }
    }

    /** External javac receives its options through an @argfile; paths with spaces must survive. */
    private static void verifyExternalJavac(File source, Path temporary, java.util.Set<String> expected)
        throws Exception {
        File javac = new File(System.getProperty("java.home"), "bin/javac"
            + (File.separatorChar == '\\' ? ".exe" : ""));
        if (!javac.isFile()) throw new AssertionError("fixture JDK has no javac: " + javac);
        Path spaced = temporary.resolve("class path with spaces");
        Files.createDirectories(spaced);
        SourceCompiler.Result external = SourceCompiler.compile(
            source,
            Collections.singletonList(spaced.toFile()),
            temporary.resolve("external classes").toFile(),
            8,
            Integer.valueOf(8),
            javac);
        if (!external.classes.keySet().equals(expected)) {
            throw new AssertionError("external javac produced " + external.classes.keySet());
        }
        if (!"\"a/b c\\\"d\"".equals(SourceCompiler.argumentFileQuote(
            File.separatorChar == '\\' ? "a\\b c\"d" : "a/b c\"d"))) {
            throw new AssertionError("argfile quoting differs");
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
        Path unrelated = temporary.resolve("classpath-user/example");
        Files.createDirectories(unrelated);
        Files.write(unrelated.resolve("Other.class"), classBytes);
        CompileClasspath.validateUserClasspath(
            Arrays.asList(first.getParent().toFile(), second.getParent().toFile()),
            Collections.singletonList(unrelated.getParent().toFile()));
        try {
            CompileClasspath.validateUserClasspath(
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

    private static void verifyProtectedPackageRejected(final String binaryName) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, binaryName.replace('.', '/'), null,
            "java/lang/Object", null);
        writer.visitEnd();
        final byte[] classBytes = writer.toByteArray();
        expectFailure(new Runnable() {
            @Override
            public void run() {
                SubmissionArchive.single(binaryName, classBytes, 8);
            }
        }, "protected package " + binaryName);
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
