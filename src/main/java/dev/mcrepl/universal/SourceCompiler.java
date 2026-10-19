package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

/** CLI-side Java compiler provider used by runtime-namespace preparation. */
final class SourceCompiler {
    private static final long COMPILER_TIMEOUT_SECONDS = 120L;
    private static final int MAX_DIAGNOSTIC_BYTES = 2 * 1024 * 1024;

    private SourceCompiler() {}

    static void preflight(int targetJavaFeature, Integer requestedRelease, File externalJavac)
        throws IOException {
        if (externalJavac != null) {
            if (!externalJavac.isFile()) {
                throw new IllegalArgumentException("javac does not exist: " + externalJavac);
            }
            CompilerProbe probe = probe(externalJavac);
            selectRelease(targetJavaFeature, requestedRelease, probe.feature);
            return;
        }
        if (ToolProvider.getSystemJavaCompiler() == null) {
            throw new IllegalStateException(
                "source compilation requires a JDK or --javac=<path>; this Java runtime has no compiler");
        }
        selectRelease(targetJavaFeature, requestedRelease, RuntimeDetector.javaFeature());
    }

    static Result compile(
        File source,
        List<File> classpath,
        File outputDirectory,
        int targetJavaFeature,
        Integer requestedRelease,
        File externalJavac) throws IOException {
        return compile(
            Collections.singletonList(source),
            classpath,
            outputDirectory,
            targetJavaFeature,
            requestedRelease,
            externalJavac);
    }

    static Result compile(
        List<File> sources,
        List<File> classpath,
        File outputDirectory,
        int targetJavaFeature,
        Integer requestedRelease,
        File externalJavac) throws IOException {
        validateInputs(sources, classpath, outputDirectory, targetJavaFeature, requestedRelease);
        if (externalJavac != null) {
            return compileExternal(
                sources, classpath, outputDirectory, targetJavaFeature, requestedRelease, externalJavac);
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException(
                "source compilation requires a JDK or --javac=<path>; this Java runtime has no compiler");
        }
        int compilerFeature = RuntimeDetector.javaFeature();
        int release = selectRelease(targetJavaFeature, requestedRelease, compilerFeature);
        List<String> options = compilerOptions(release, compilerFeature, classpath, false);
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
        StandardJavaFileManager manager = compiler.getStandardFileManager(
            diagnostics, Locale.ROOT, StandardCharsets.UTF_8);
        try {
            manager.setLocation(StandardLocation.CLASS_OUTPUT, Collections.singletonList(outputDirectory));
            if (!classpath.isEmpty()) manager.setLocation(StandardLocation.CLASS_PATH, classpath);
            Iterable<? extends JavaFileObject> units =
                manager.getJavaFileObjectsFromFiles(sources);
            Boolean success = compiler.getTask(null, manager, diagnostics, options, null, units).call();
            if (!Boolean.TRUE.equals(success)) {
                throw new IOException("compilation failed:\n" + formatDiagnostics(diagnostics));
            }
        } finally {
            manager.close();
        }
        return new Result(
            collectClasses(outputDirectory.toPath()),
            "in-process javac " + System.getProperty("java.version"),
            release,
            options);
    }

    private static Result compileExternal(
        List<File> sources,
        List<File> classpath,
        File outputDirectory,
        int targetJavaFeature,
        Integer requestedRelease,
        File javac) throws IOException {
        if (!javac.isFile()) throw new IllegalArgumentException("javac does not exist: " + javac);
        CompilerProbe probe = probe(javac);
        int release = selectRelease(targetJavaFeature, requestedRelease, probe.feature);
        List<String> options = compilerOptions(release, probe.feature, classpath, true);
        List<String> arguments = new ArrayList<String>(options);
        arguments.add("-d");
        arguments.add(outputDirectory.getAbsolutePath());
        for (File source : sources) arguments.add(source.getAbsolutePath());
        // An attached modpack classpath easily exceeds Windows' 32K command-line limit.
        File argumentFile = new File(outputDirectory, ".mcrepl-javac.args");
        StringBuilder argumentText = new StringBuilder();
        for (String argument : arguments) argumentText.append(argumentFileQuote(argument)).append('\n');
        Files.write(argumentFile.toPath(), argumentText.toString().getBytes(StandardCharsets.UTF_8));

        File log = new File(outputDirectory, ".mcrepl-javac.log");
        ProcessBuilder builder = new ProcessBuilder(
            javac.getAbsolutePath(), "@" + argumentFile.getAbsolutePath());
        builder.redirectErrorStream(true);
        builder.redirectOutput(log);
        Process process = builder.start();
        boolean completed;
        try {
            completed = process.waitFor(COMPILER_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            process.destroy();
            Thread.currentThread().interrupt();
            throw new IOException("external javac was interrupted", interrupted);
        }
        if (!completed) {
            process.destroy();
            try {
                if (!process.waitFor(2L, TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException interrupted) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
            throw new IOException("external javac exceeded " + COMPILER_TIMEOUT_SECONDS + " seconds");
        }
        String output = readBounded(log, MAX_DIAGNOSTIC_BYTES);
        Files.deleteIfExists(log.toPath());
        Files.deleteIfExists(argumentFile.toPath());
        if (process.exitValue() != 0) {
            throw new IOException("external javac exited " + process.exitValue() + ":\n" + output);
        }
        return new Result(collectClasses(outputDirectory.toPath()), probe.identity, release, options);
    }

    /**
     * Quotes one javac @argfile argument. Both javac 8 and 9+ treat a backslash inside quotes as an
     * escape, so Windows separators become forward slashes and remaining specials are escaped.
     */
    static String argumentFileQuote(String argument) {
        String value = File.separatorChar == '\\' ? argument.replace('\\', '/') : argument;
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private static CompilerProbe probe(File javac) throws IOException {
        // Output goes to a file so the timeout applies even if javac never closes its stdout.
        File log = File.createTempFile("mcrepl-javac-probe-", ".log");
        String identity;
        Process process;
        try {
            ProcessBuilder builder = new ProcessBuilder(javac.getAbsolutePath(), "-version");
            builder.redirectErrorStream(true);
            builder.redirectOutput(log);
            process = builder.start();
            try {
                if (!process.waitFor(10L, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    throw new IOException("timed out probing " + javac);
                }
            } catch (InterruptedException interrupted) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
                throw new IOException("javac probe was interrupted", interrupted);
            }
            identity = readBounded(log, 64 * 1024).trim();
        } finally {
            Files.deleteIfExists(log.toPath());
        }
        if (process.exitValue() != 0) throw new IOException("cannot probe javac: " + identity);
        int feature = parseJavacFeature(identity);
        return new CompilerProbe(identity, feature);
    }

    static int parseJavacFeature(String versionOutput) {
        String text = versionOutput == null ? "" : versionOutput.trim();
        int space = text.lastIndexOf(' ');
        String version = space >= 0 ? text.substring(space + 1) : text;
        if (version.startsWith("1.")) version = version.substring(2);
        int end = 0;
        while (end < version.length() && Character.isDigit(version.charAt(end))) end++;
        if (end == 0) throw new IllegalArgumentException("unrecognized javac version: " + versionOutput);
        return Integer.parseInt(version.substring(0, end));
    }

    private static int selectRelease(int target, Integer requested, int compiler) {
        int release = requested == null ? Math.min(target, compiler) : requested.intValue();
        if (release < 8) throw new IllegalArgumentException("source compilation below Java 8 is unsupported");
        if (release > target) {
            throw new IllegalArgumentException(
                "requested Java release " + release + " exceeds target Java " + target);
        }
        if (release > compiler) {
            throw new IllegalArgumentException(
                "requested Java release " + release + " exceeds compiler Java " + compiler);
        }
        return release;
    }

    private static List<String> compilerOptions(
        int release,
        int compilerFeature,
        List<File> classpath,
        boolean external) {
        List<String> options = new ArrayList<String>();
        options.add("-encoding");
        options.add("UTF-8");
        options.add("-proc:none");
        options.add("-g:none");
        options.add("-Xlint:none");
        if (compilerFeature >= 9) {
            options.add("--release");
            options.add(Integer.toString(release));
        } else {
            options.add("-source");
            options.add(Integer.toString(release));
            options.add("-target");
            options.add(Integer.toString(release));
        }
        if (external && !classpath.isEmpty()) {
            options.add("-classpath");
            options.add(joinClasspath(classpath));
        }
        return options;
    }

    private static String joinClasspath(List<File> classpath) {
        StringBuilder result = new StringBuilder();
        for (File entry : classpath) {
            if (result.length() > 0) result.append(File.pathSeparatorChar);
            result.append(entry.getAbsolutePath());
        }
        return result.toString();
    }

    private static void validateInputs(
        List<File> sources,
        List<File> classpath,
        File outputDirectory,
        int targetJavaFeature,
        Integer requestedRelease) throws IOException {
        if (sources.isEmpty()) throw new IllegalArgumentException("no Java sources were provided");
        for (File source : sources) {
            if (!source.isFile() || !source.getName().endsWith(".java")) {
                throw new IllegalArgumentException("source is not a .java file: " + source);
            }
        }
        if (targetJavaFeature < 8) throw new IllegalArgumentException("target Java feature is invalid");
        if (requestedRelease != null && requestedRelease.intValue() < 8) {
            throw new IllegalArgumentException("requested Java release is invalid");
        }
        for (File entry : classpath) {
            if (!entry.exists()) throw new IllegalArgumentException("classpath entry does not exist: " + entry);
        }
        Files.createDirectories(outputDirectory.toPath());
        if (!outputDirectory.isDirectory()) {
            throw new IllegalArgumentException("compiler output is not a directory: " + outputDirectory);
        }
    }

    private static Map<String, byte[]> collectClasses(final Path root) throws IOException {
        final List<Path> files = new ArrayList<Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isSymbolicLink()) {
                    throw new IllegalArgumentException("compiler output contains a symbolic link: " + file);
                }
                if (file.getFileName().toString().endsWith(".class")) files.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(files, new Comparator<Path>() {
            @Override
            public int compare(Path left, Path right) {
                return left.toString().compareTo(right.toString());
            }
        });
        if (files.isEmpty()) throw new IOException("compiler produced no classes");
        if (files.size() > SubmissionArchive.MAX_CLASSES) {
            throw new IOException("compiler produced more than " + SubmissionArchive.MAX_CLASSES + " classes");
        }
        Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
        int total = 0;
        for (Path file : files) {
            Path relative = root.relativize(file);
            if (relative.isAbsolute() || relative.toString().startsWith("..")) {
                throw new IOException("compiler output escapes its directory: " + file);
            }
            String name = relative.toString().replace(File.separatorChar, '/');
            String binaryName = name.substring(0, name.length() - 6).replace('/', '.');
            byte[] bytes = Files.readAllBytes(file);
            total += bytes.length;
            if (bytes.length > SubmissionArchive.MAX_CLASS_BYTES || total > SubmissionArchive.MAX_EXPANDED_BYTES) {
                throw new IOException("compiler output exceeds submission limits");
            }
            if (classes.put(binaryName, bytes) != null) throw new IOException("duplicate compiler output: " + binaryName);
        }
        return classes;
    }

    private static String formatDiagnostics(DiagnosticCollector<JavaFileObject> diagnostics) {
        StringBuilder result = new StringBuilder();
        for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
            if (result.length() > 0) result.append('\n');
            if (diagnostic.getSource() != null) result.append(diagnostic.getSource().getName());
            if (diagnostic.getLineNumber() >= 0) result.append(':').append(diagnostic.getLineNumber());
            result.append(": ").append(diagnostic.getKind().name().toLowerCase(Locale.ROOT));
            result.append(": ").append(diagnostic.getMessage(Locale.ROOT));
            if (result.length() > MAX_DIAGNOSTIC_BYTES) {
                return result.substring(0, MAX_DIAGNOSTIC_BYTES) + "\n[diagnostics truncated]";
            }
        }
        return result.toString();
    }

    private static String readBounded(File file, int maximum) throws IOException {
        InputStream input = Files.newInputStream(file.toPath());
        try {
            return new String(readBounded(input, maximum), StandardCharsets.UTF_8);
        } finally {
            input.close();
        }
    }

    private static byte[] readBounded(InputStream input, int maximum) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        boolean truncated = false;
        while ((read = input.read(buffer)) >= 0) {
            int remaining = maximum - output.size();
            if (remaining > 0) output.write(buffer, 0, Math.min(remaining, read));
            if (read > remaining) truncated = true;
        }
        if (truncated) output.write("\n[output truncated]".getBytes(StandardCharsets.UTF_8));
        return output.toByteArray();
    }

    static final class Result {
        final Map<String, byte[]> classes;
        final String compilerIdentity;
        final int release;
        final List<String> options;

        Result(Map<String, byte[]> classes, String compilerIdentity, int release, List<String> options) {
            this.classes = Collections.unmodifiableMap(new LinkedHashMap<String, byte[]>(classes));
            this.compilerIdentity = compilerIdentity;
            this.release = release;
            this.options = Collections.unmodifiableList(new ArrayList<String>(options));
        }
    }

    private static final class CompilerProbe {
        final String identity;
        final int feature;

        CompilerProbe(String identity, int feature) {
            this.identity = identity;
            this.feature = feature;
        }
    }
}
