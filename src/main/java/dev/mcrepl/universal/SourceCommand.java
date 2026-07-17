package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Source preparation commands kept entirely in the CLI process. */
final class SourceCommand {
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");

    private SourceCommand() {}

    static void run(String[] arguments, boolean execute) throws Exception {
        Options options = Options.parse(arguments, execute);
        Map<String, Object> info = Json.decodeObject(Main.request(options.pid, "GET", "/info", null));
        int protocol = number(info.get("protocol"), "target info protocol");
        if (protocol < Bootstrap.PROTOCOL) {
            throw new IllegalArgumentException(
                "target protocol " + protocol + " cannot accept multi-class source submissions; expected "
                    + Bootstrap.PROTOCOL);
        }
        int targetJava = number(info.get("javaFeature"), "target info javaFeature");
        if (!"runtime".equals(options.sourceNamespace)) {
            throw new IllegalArgumentException(
                "source namespace " + options.sourceNamespace
                    + " is not implemented yet; Phase 0A requires --source-namespace=runtime");
        }

        Path temporary = Files.createTempDirectory("mcrepl-prepare-");
        try {
            File output = temporary.resolve("classes").toFile();
            SourceCompiler.Result compiled = SourceCompiler.compile(
                options.source,
                options.classpath,
                output,
                targetJava,
                options.release,
                options.javac);
            String entryClass = options.className == null
                ? inferEntryClass(options.source) : options.className;
            if (!compiled.classes.containsKey(entryClass)) {
                throw new IllegalArgumentException(
                    "entry class " + entryClass + " was not produced; classes=" + compiled.classes.keySet());
            }
            byte[] archive = SubmissionArchive.pack(compiled.classes);
            String hash = sha256(archive);
            report(options, compiled, targetJava, archive.length, hash);
            if (execute) {
                String path = "/exec?class=" + Main.encode(entryClass)
                    + "&method=" + Main.encode(options.method)
                    + "&mode=" + Main.encode(options.mode);
                System.out.println(Main.request(
                    options.pid, "POST", path, archive, SubmissionArchive.CONTENT_TYPE));
            } else {
                writeAtomically(options.output.toPath(), archive);
                Map<String, Object> result = new LinkedHashMap<String, Object>();
                result.put("ok", Boolean.TRUE);
                result.put("output", options.output.getCanonicalPath());
                result.put("entryClass", entryClass);
                result.put("sourceNamespace", options.sourceNamespace);
                result.put("targetJavaFeature", Integer.valueOf(targetJava));
                result.put("compiler", compiled.compilerIdentity);
                result.put("release", Integer.valueOf(compiled.release));
                result.put("classCount", Integer.valueOf(compiled.classes.size()));
                result.put("archiveBytes", Integer.valueOf(archive.length));
                result.put("sha256", hash);
                System.out.println(Json.encode(result));
            }
        } finally {
            deleteTree(temporary);
        }
    }

    private static void report(
        Options options,
        SourceCompiler.Result compiled,
        int targetJava,
        int archiveBytes,
        String hash) {
        System.err.println("[mcrepl] prepared sourceNamespace=" + options.sourceNamespace
            + " targetJava=" + targetJava
            + " compiler=\"" + compiled.compilerIdentity + "\""
            + " release=" + compiled.release
            + " classes=" + compiled.classes.size()
            + " archiveBytes=" + archiveBytes
            + " sha256=" + hash);
        if (options.verbose) {
            System.err.println("[mcrepl] compilerOptions=" + compiled.options);
            System.err.println("[mcrepl] classpath=" + options.classpath);
            System.err.println("[mcrepl] classes=" + compiled.classes.keySet());
        }
    }

    private static String inferEntryClass(File source) throws IOException {
        String text = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
        Matcher matcher = PACKAGE.matcher(text);
        String packageName = matcher.find() ? matcher.group(1) : "";
        String fileName = source.getName();
        String simpleName = fileName.substring(0, fileName.length() - ".java".length());
        return packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
    }

    private static int number(Object value, String label) {
        if (!(value instanceof Number)) throw new IllegalArgumentException(label + " is absent or invalid");
        return ((Number) value).intValue();
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder result = new StringBuilder(digest.length * 2);
        for (byte value : digest) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static void writeAtomically(Path output, byte[] bytes) throws IOException {
        Path absolute = output.toAbsolutePath();
        Path parent = absolute.getParent();
        if (parent == null) throw new IllegalArgumentException("output has no parent directory: " + output);
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, absolute.getFileName().toString() + "-", ".tmp");
        boolean moved = false;
        try {
            Files.write(temporary, bytes);
            try {
                Files.move(
                    temporary, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) Files.deleteIfExists(temporary);
        }
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) return;
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
                    if (failure != null) throw failure;
                    Files.deleteIfExists(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException cleanupFailure) {
            System.err.println("[mcrepl] warning: cannot remove temporary preparation directory "
                + root + ": " + cleanupFailure.getMessage());
        }
    }

    private static final class Options {
        String pid;
        File source;
        String mode = "async";
        String method = "run";
        String className;
        String sourceNamespace = "runtime";
        final List<File> classpath = new ArrayList<File>();
        File javac;
        Integer release;
        File output;
        boolean verbose;

        static Options parse(String[] arguments, boolean execute) throws IOException {
            if (arguments.length < 2) {
                throw new IllegalArgumentException(
                    (execute ? "run" : "prepare") + " requires <pid> <source.java>");
            }
            Options result = new Options();
            result.pid = arguments[0];
            result.source = new File(arguments[1]).getCanonicalFile();
            for (String argument : Arrays.copyOfRange(arguments, 2, arguments.length)) {
                if (argument.startsWith("--mode=")) result.mode = argument.substring(7);
                else if (argument.startsWith("--method=")) result.method = argument.substring(9);
                else if (argument.startsWith("--class=")) result.className = argument.substring(8);
                else if (argument.startsWith("--source-namespace=")) {
                    result.sourceNamespace = argument.substring("--source-namespace=".length());
                } else if (argument.startsWith("--classpath=")) {
                    String value = argument.substring("--classpath=".length());
                    if (!value.isEmpty()) {
                        for (String entry : value.split(Pattern.quote(File.pathSeparator), -1)) {
                            if (!entry.isEmpty()) result.classpath.add(new File(entry).getCanonicalFile());
                        }
                    }
                } else if (argument.startsWith("--javac=")) {
                    result.javac = new File(argument.substring(8)).getCanonicalFile();
                } else if (argument.startsWith("--release=")) {
                    result.release = Integer.valueOf(argument.substring(10));
                } else if (argument.startsWith("--out=")) {
                    result.output = new File(argument.substring(6)).getCanonicalFile();
                } else if ("--verbose".equals(argument)) result.verbose = true;
                else throw new IllegalArgumentException("unknown source option: " + argument);
            }
            if (!result.source.isFile()) throw new IllegalArgumentException("source not found: " + result.source);
            if (!"async".equals(result.mode) && !"client-main".equals(result.mode)
                && !"server-main".equals(result.mode)) {
                throw new IllegalArgumentException("unsupported execution mode: " + result.mode);
            }
            if (!execute && result.output == null) {
                throw new IllegalArgumentException("prepare requires --out=<classes.jar>");
            }
            return result;
        }
    }
}
