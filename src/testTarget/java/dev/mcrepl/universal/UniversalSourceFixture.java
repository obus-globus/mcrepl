package dev.mcrepl.universal;

import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/** Launchless proofs for universal source metadata, stripping, and safe import qualification. */
public final class UniversalSourceFixture {
    private UniversalSourceFixture() {}

    public static void main(String[] arguments) throws Exception {
        verifySpecialization();
        verifySidecarSpecialization();
        verifyAttachedGraphSpecialization();
        verifyQualifiedAndContainerAnnotations();
        verifyFailures();
        System.out.println("Universal source specialization fixture passed");
    }

    private static void verifySidecarSpecialization() throws Exception {
        UniversalSource sidecar = UniversalSource.parseSidecar("src/Helper.java",
            "import dev.mcrepl.api.Ver;\n"
                + "import java.time.Instant;\n"
                + "@Ver(\"[,1.12.2]\") final class Helper$legacy { static int value() { return 7; } }\n"
                + "@Ver(\"[1.13,]\") final class Helper$modern {"
                + " static Object value() { return Instant.EPOCH; } }\n");
        UniversalSource.Specialized legacy = sidecar.specialize(
            new UniversalSource.Target("1.7.10", "forge", "client"));
        check(legacy.sourceMapping == null, "sidecar does not own a source mapping");
        check(legacy.source.contains("class Helper"), "sidecar top-level name normalized");
        check(!legacy.source.contains("Instant.EPOCH"), "sidecar wrong-era type removed");
        check(!legacy.source.contains("import "), "sidecar imports removed");

        expectFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalSource.parseSidecar("BadSidecar.java",
                    imports()
                        + "@ReplTarget(versions=\"[1.7.10,1.21.4]\", defaultMapping=\"mojmap\")\n"
                        + "final class BadSidecar {}\n");
            }
        }, "entry file");
    }

    private static void verifySpecialization() throws Exception {
        UniversalSource parsed = UniversalSource.parse("UniversalFixtureRepl.java", source());
        UniversalSource.Specialized legacy = parsed.specialize(
            new UniversalSource.Target("1.7.10", "forge", "client"));
        check("mcp".equals(legacy.sourceMapping), "legacy mapping override");
        check(legacy.source.contains("void send()"), "legacy method normalized");
        check(!legacy.source.contains("void send$legacy"), "legacy method suffix removed");
        check(!legacy.source.contains("void send$modern"), "modern method removed");
        check(legacy.source.contains("java.util.List<String>"), "legacy import qualified");
        check(!legacy.source.contains("java.time.Instant"), "removed modern import use disappeared");
        check(legacy.source.contains("static final int VALUE = 7"), "field normalized");
        check(legacy.source.contains("class Era"), "nested type normalized");
        check(legacy.source.contains("int legitimate$dollar"), "unannotated dollar name retained");
        check(legacy.source.contains(
            "java.util.Comparator.comparing(java.io.File::getName)"),
            "method-reference qualifier imports qualified");
        check(legacy.source.contains("\"send$legacy\""), "string literal was not rewritten");
        check(!legacy.source.contains("@Ver"), "@Ver annotations removed");
        check(!legacy.source.contains("@ReplTarget"), "@ReplTarget annotation removed");
        check(!legacy.source.contains("import "), "all explicit imports removed");
        check(legacy.source.contains("List();"), "method invocation matching imported type was not qualified");
        check(legacy.source.contains("@dev.mcrepl.api.ReplMode(\"client-main\")"),
            "@ReplMode is kept and qualified for the compiled entry class");
        compile(legacy.source);

        UniversalSource.Specialized modern = parsed.specialize(
            new UniversalSource.Target("1.21.4", "fabric", "server"));
        check("mojmap".equals(modern.sourceMapping), "modern default mapping");
        check(modern.source.contains("void send()"), "modern method normalized");
        check(!modern.source.contains("void send$legacy"), "legacy method removed");
        check(modern.source.contains("java.time.Instant.now()"), "modern import qualified");
        check(!modern.source.contains("java.util.List"), "removed legacy import use disappeared");
        check(modern.source.contains("void modernOnlyHelper()"), "safe member gap retained where selected");
        compile(modern.source);

        expectFailure(new CheckedRunnable() {
            @Override
            public void run() {
                parsed.specialize(new UniversalSource.Target("1.6.4", "forge", "client"));
            }
        }, "outside @ReplTarget");
    }

    private static void verifyAttachedGraphSpecialization() throws Exception {
        File root = Files.createTempDirectory("mcrepl-attached-universal-fixture-").toFile();
        try {
            File entry = new File(root, "AttachedRepl.java");
            File helper = new File(root, "AttachedRepl/src/Helper.java");
            File resource = new File(root, "AttachedRepl/resources/demo/value.txt");
            helper.getParentFile().mkdirs();
            resource.getParentFile().mkdirs();
            Files.write(entry.toPath(), (
                "import dev.mcrepl.api.ReplTarget;\n"
                    + "import dev.mcrepl.api.Ver;\n"
                    + "@ReplTarget(versions=\"[1.21.3,1.21.4]\", loaders=\"vanilla\","
                    + " sides=\"client\", defaultMapping=\"mojmap\")\n"
                    + "public final class AttachedRepl {\n"
                    + "  public static Object run() { return value() + Helper.value(); }\n"
                    + "  @Ver(\"1.21.3\") static int value$selected() { return 3; }\n"
                    + "  @Ver(\"1.21.4\") static int value$later() { return 4; }\n"
                    + "}\n").getBytes(StandardCharsets.UTF_8));
            Files.write(helper.toPath(), (
                "import dev.mcrepl.api.Ver;\n"
                    + "@Ver(\"1.21.3\") final class Helper$selected {"
                    + " static int value() { return 7; } }\n"
                    + "@Ver(\"1.21.4\") final class Helper$later {"
                    + " static int value() { return 8; } }\n")
                .getBytes(StandardCharsets.UTF_8));
            Files.write(resource.toPath(), new byte[] {'R'});

            Map<String, Object> target = new LinkedHashMap<String, Object>();
            target.put("minecraftVersion", "1.21.3");
            target.put("loader", "vanilla");
            target.put("distributionSide", "client");
            Map<String, Object> info = new LinkedHashMap<String, Object>();
            info.put("target", target);

            AttachedUniversalSource.Plan plan =
                AttachedUniversalSource.detect(entry, info);
            check(plan != null, "attached universal graph detected");
            check("mojmap".equals(plan.sourceMapping), "attached mapping selected");
            File specialized = plan.materialize(
                new File(root, "specialized").toPath());
            String entrySource = new String(
                Files.readAllBytes(specialized.toPath()), StandardCharsets.UTF_8);
            String helperSource = new String(Files.readAllBytes(
                new File(root, "specialized/AttachedRepl/src/Helper.java").toPath()),
                StandardCharsets.UTF_8);
            check(entrySource.contains("int value()"), "attached entry member normalized");
            check(!entrySource.contains("value$later"), "attached wrong entry member removed");
            check(helperSource.contains("class Helper"), "attached sidecar type normalized");
            check(!helperSource.contains("Helper$later"), "attached wrong sidecar removed");
            check(new File(
                root, "specialized/AttachedRepl/resources/demo/value.txt").isFile(),
                "attached resource retained");
        } finally {
            delete(root);
        }
    }

    private static void verifyQualifiedAndContainerAnnotations() throws Exception {
        UniversalSource container = UniversalSource.parse("Container.java",
            imports()
                + "import dev.mcrepl.api.SourceMappings;\n"
                + "@ReplTarget(versions=\"[1.7.10,1.21.4]\", defaultMapping=\"mojmap\")\n"
                + "@SourceMappings({@SourceMapping(value=\"mcp\", versions=\"[,1.12.2]\"),"
                + " @SourceMapping(value=\"yarn\", versions=\"[1.14,1.14.3]\")})\n"
                + "public class Container { public static Object run(Object c) { return null; } }\n");
        UniversalSource.Specialized legacy = container.specialize(
            new UniversalSource.Target("1.7.10", "forge", "client"));
        check("mcp".equals(legacy.sourceMapping), "explicit @SourceMappings rules apply");
        check("yarn".equals(container.specialize(
            new UniversalSource.Target("1.14.2", "fabric", "client")).sourceMapping),
            "every contained @SourceMapping applies");
        check(!legacy.source.contains("@SourceMapping"), "@SourceMappings container removed");

        File root = Files.createTempDirectory("mcrepl-qualified-target-fixture-").toFile();
        try {
            File entry = new File(root, "Qualified.java");
            Files.write(entry.toPath(), (
                "@dev.mcrepl.api.ReplTarget(versions=\"[1.21.3,1.21.4]\", loaders=\"vanilla\","
                    + " sides=\"client\", defaultMapping=\"mojmap\")\n"
                    + "public final class Qualified { public static Object run() { return null; } }\n")
                .getBytes(StandardCharsets.UTF_8));
            Map<String, Object> target = new LinkedHashMap<String, Object>();
            target.put("minecraftVersion", "1.21.4");
            target.put("loader", "vanilla");
            target.put("distributionSide", "client");
            Map<String, Object> info = new LinkedHashMap<String, Object>();
            info.put("target", target);
            AttachedUniversalSource.Plan plan = AttachedUniversalSource.detect(entry, info);
            check(plan != null && "mojmap".equals(plan.sourceMapping),
                "fully qualified @ReplTarget is detected for attached runs");
        } finally {
            delete(root);
        }
    }

    private static void verifyFailures() throws Exception {
        expectParseFailure("@ReplTarget(versions=\"[1.7.10,]\")",
            "closed lower and upper bounds");
        expectParseFailure("import java.util.*;", "wildcard imports");
        expectParseFailure("import static java.util.Collections.emptyList;", "static imports");
        expectParseFailure("import java.util.List;", "int List;", "variable List shadows imported type");
        expectParseFailure("@ReplTarget(versions=\"[1.7.10,1.21.4]\", loader=\"forge\")",
            "unknown argument loader");
        expectParseFailure("@ReplTarget(versions=\"[1.7.10,1.21.4]\", loaders=\"fabrci\")",
            "unsupported selector fabrci");

        final UniversalSource overlap = UniversalSource.parse("Overlap.java",
            imports()
                + "@ReplTarget(versions=\"[1.7.10,1.21.4]\", defaultMapping=\"mojmap\")\n"
                + "@SourceMapping(value=\"mcp\", versions=\"[,1.12.2]\")\n"
                + "@SourceMapping(value=\"yarn\", versions=\"[1.12.2,]\")\n"
                + "public class Overlap { public static Object run(Object c) { return null; } }\n");
        expectFailure(new CheckedRunnable() {
            @Override
            public void run() {
                overlap.specialize(new UniversalSource.Target("1.12.2", "fabric", "client"));
            }
        }, "overlapping @SourceMapping");

        final UniversalSource missing = UniversalSource.parse("Missing.java",
            imports()
                + "@ReplTarget(versions=\"[1.7.10,1.21.4]\")\n"
                + "@SourceMapping(value=\"mcp\", versions=\"[,1.12.2]\")\n"
                + "public class Missing { public static Object run(Object c) { return null; } }\n");
        expectFailure(new CheckedRunnable() {
            @Override
            public void run() {
                missing.specialize(new UniversalSource.Target("1.21.4", "vanilla", "server"));
            }
        }, "has no @SourceMapping");
    }

    private static String source() {
        return imports()
            + "import java.util.List;\n"
            + "import java.util.Comparator;\n"
            + "import java.io.File;\n"
            + "import java.time.Instant;\n"
            + "import dev.mcrepl.api.ReplMode;\n"
            + "@ReplTarget(versions=\"[1.7.10,26.2]\", defaultMapping=\"mojmap\")\n"
            + "@SourceMapping(value=\"mcp\", versions=\"[,1.12.2]\")\n"
            + "@ReplMode(\"client-main\")\n"
            + "public class UniversalFixtureRepl {\n"
            + "  public UniversalFixtureRepl() {}\n"
            + "  public static Object run(Object context) {\n"
            + "    Comparator.comparing(File::getName); send(); List(); return VALUE;\n"
            + "  }\n"
            + "  private static void List() {}\n"
            + "  @Ver(\"[,1.12.2]\") private static void send$legacy() {\n"
            + "    List<String> values = new java.util.ArrayList<String>();\n"
            + "    if (values.size() == 99) throw new AssertionError(\"send$legacy\");\n"
            + "  }\n"
            + "  @Ver(\"[1.13,]\") private static void send$modern() { Instant.now(); }\n"
            + "  @Ver(\"[,1.12.2]\") private static final int VALUE$legacy = 7;\n"
            + "  @Ver(\"[1.13,]\") private static final int VALUE$modern = 8;\n"
            + "  @Ver(\"[,1.12.2]\") static class Era$legacy {}\n"
            + "  @Ver(\"[1.13,]\") static class Era$modern {}\n"
            + "  @Ver(\"[1.20,]\") private static void modernOnlyHelper() {}\n"
            + "  private int legitimate$dollar;\n"
            + "}\n";
    }

    private static String imports() {
        return "import dev.mcrepl.api.ReplTarget;\n"
            + "import dev.mcrepl.api.SourceMapping;\n"
            + "import dev.mcrepl.api.Ver;\n";
    }

    private static void expectParseFailure(String inserted, String expected) throws Exception {
        expectParseFailure(inserted, "", expected);
    }

    private static void expectParseFailure(String inserted, String member, final String expected) throws Exception {
        final String candidate = imports()
            + inserted + "\n"
            + (inserted.startsWith("@ReplTarget") ? "" :
                "@ReplTarget(versions=\"[1.7.10,1.21.4]\", defaultMapping=\"mojmap\")\n")
            + "public class Bad { " + member + " public static Object run(Object c) { return null; } }\n";
        expectFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalSource.parse("Bad.java", candidate);
            }
        }, expected);
    }

    private static void compile(String source) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
        JavaFileObject input = new TextSource("UniversalFixtureRepl.java", source);
        File output = null;
        try {
            output = Files.createTempDirectory("mcrepl-universal-source-fixture-").toFile();
            Boolean result = compiler.getTask(null, null, diagnostics,
                Arrays.asList("-proc:none", "-Xlint:none", "-d", output.getAbsolutePath()),
                null, Collections.singletonList(input)).call();
            check(Boolean.TRUE.equals(result), "specialized source compiles: " + diagnostics.getDiagnostics());
        } catch (Exception failure) {
            throw new AssertionError("cannot compile specialized source", failure);
        } finally {
            delete(output);
        }
    }

    private static void delete(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        if (!file.delete()) file.deleteOnExit();
    }

    private static void expectFailure(CheckedRunnable action, String expected) throws Exception {
        try {
            action.run();
            throw new AssertionError("expected failure containing " + expected);
        } catch (IllegalArgumentException expectedFailure) {
            check(String.valueOf(expectedFailure.getMessage()).contains(expected),
                "failure message contains " + expected + ": " + expectedFailure.getMessage());
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private interface CheckedRunnable {
        void run() throws Exception;
    }

    private static final class TextSource extends SimpleJavaFileObject {
        private final String source;

        TextSource(String fileName, String source) {
            super(URI.create("string:///" + fileName), JavaFileObject.Kind.SOURCE);
            this.source = source;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return source;
        }
    }
}
