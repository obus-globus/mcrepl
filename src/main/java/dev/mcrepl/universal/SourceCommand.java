package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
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
import java.util.regex.Pattern;

/** Source preparation commands kept entirely in the CLI process. */
final class SourceCommand {
    private SourceCommand() {}

    static void usage(boolean execute) {
        usage(execute ? "run" : "prepare");
    }

    static void usage(String command) {
        boolean execute = "run".equals(command) || "toggle".equals(command);
        if (!execute && !"prepare".equals(command)) {
            throw new IllegalArgumentException("unsupported source command help: " + command);
        }
        System.out.println("Usage: java -jar mcrepl.jar " + command
            + " <pid|+> <" + (execute ? "source.java|bundle.mcrepl" : "source.java") + ">"
            + (execute ? " [options]" : " --out=<submission.zip> [options]"));
        System.out.println();
        if ("toggle".equals(command)) {
            System.out.println(
                "Uninstall an installed REPL, or compile/select and install it when absent.");
        } else {
            System.out.println(execute
                ? "Compile/remap Java source, or select and execute a precompiled universal bundle."
                : "Compile and optionally remap Java source into an mcREPL submission archive.");
        }
        System.out.println("Use '+' as the PID only when exactly one filtered Minecraft candidate exists.");
        System.out.println();
        System.out.println("Options:");
        if (execute) {
            System.out.println("  --mode=async|client-main|server-main  Execution lane; default: the entry class's");
            System.out.println("                                         @ReplMode, else async.");
            if ("run".equals(command)) {
                System.out.println("  --replace                             Atomically replace the same entry class;");
                System.out.println("                                         without --mode or @ReplMode it keeps the");
                System.out.println("                                         installed generation's lane.");
            }
            System.out.println();
            System.out.println("Java source options (not accepted with a .mcrepl bundle):");
        } else {
            System.out.println("  --out=<submission.zip>                Required output archive path.");
        }
        System.out.println("  --class=<binary-name>                 Entry class; inferred from source by default.");
        System.out.println("  --source-namespace=runtime|mojmap|yarn|mcp|feather");
        System.out.println("                                         Source names; default: runtime.");
        System.out.println("  --classpath=<paths>                   Extra compile paths, separated by the OS path separator.");
        System.out.println("  --javac=<path>                        External javac executable.");
        System.out.println("  --release=<java-version>              Requested compiler release, capped by target Java.");
        System.out.println("  --minecraft=<exact-version>           Exact version for mapped source when target evidence needs it.");
        System.out.println("  --cache=<directory>                   Artifact and generated-JAR cache directory.");
        System.out.println("  --offline                             Forbid mapping/artifact downloads.");
        System.out.println("  --refresh                             Refresh remote provider references; conflicts with --offline.");
        System.out.println("  --verbose                             Print compiler, classpath, classes, and mapping profile.");
        if (execute) {
            System.out.println();
            System.out.println("The entry class must declare run() or run(java.util.Map<String, Object> context).");
            System.out.println("Annotate it with @dev.mcrepl.api.ReplMode(\"client-main\") (or another lane) to");
            System.out.println("declare the lane it needs; bundles and dropped files honor it too.");
        }
        System.out.println();
        System.out.println("Mapped source data is downloaded on demand and cached; it is not embedded in mcrepl.jar.");
        System.out.println("Optional <name>/src Java sidecars and <name>/resources files are discovered automatically.");
        System.out.println("An @ReplTarget graph is specialized to the attached target and selects its declared mapping.");
        System.out.println("Compilation requires an in-process JDK compiler or --javac; the target may run on a JRE.");
    }

    static void run(String[] arguments, boolean execute) throws Exception {
        run(Options.parse(arguments, execute, execute ? "run" : "prepare"), execute);
    }

    static void run(Options options, boolean execute) throws Exception {
        Prepared prepared = prepare(options);
        if (execute) {
            System.out.println(execute(prepared, options.replace));
        } else {
            write(prepared);
        }
    }

    static Prepared prepare(Options options) throws Exception {
        options.pid = TargetCandidates.resolveActivePid(options.pid);
        Map<String, Object> info = Json.decodeObject(Main.request(options.pid, "GET", "/info", null));
        int protocol = number(info.get("protocol"), "target info protocol");
        if (protocol < Bootstrap.PROTOCOL) {
            throw new IllegalArgumentException(
                "target protocol " + protocol + " cannot accept multi-class source submissions; expected "
                    + Bootstrap.PROTOCOL);
        }
        int targetJava = number(info.get("javaFeature"), "target info javaFeature");
        SourceCompiler.preflight(targetJava, options.release, options.javac);
        AttachedUniversalSource.Plan universal =
            AttachedUniversalSource.detect(options.source, info);
        if (universal != null) {
            if (options.sourceNamespaceExplicit
                && !options.sourceNamespace.equals(universal.sourceMapping)) {
                throw new IllegalArgumentException("@ReplTarget source graph selects "
                    + universal.sourceMapping + " for " + universal.target
                    + "; remove --source-namespace or use that exact namespace");
            }
            options.sourceNamespace = universal.sourceMapping;
            if (options.minecraftVersion != null
                && !options.minecraftVersion.equals(universal.target.version)) {
                throw new IllegalArgumentException("--minecraft=" + options.minecraftVersion
                    + " conflicts with attached target " + universal.target.version);
            }
            options.minecraftVersion = universal.target.version;
        } else if ("runtime".equals(options.sourceNamespace) && options.minecraftVersion != null) {
            // Checked only now: an @ReplTarget source selects its own namespace and may be given
            // a --minecraft that matches the attached target.
            throw new IllegalArgumentException("--minecraft applies to mapped source namespaces, not runtime");
        }
        MappedSourceProvider.Resolution mapping = null;
        AttachedTargetSnapshot.Snapshot snapshot = null;
        List<File> compileClasspath = new ArrayList<File>();
        ArtifactCache cache = new ArtifactCache(
            options.cache == null ? ArtifactCache.defaultRoot() : options.cache);
        if ("runtime".equals(options.sourceNamespace)) {
            snapshot = AttachedTargetSnapshot.capture(info, options.classpath, cache);
            compileClasspath.addAll(snapshot.classpath);
            if (!snapshot.skippedOrigins.isEmpty()) {
                System.err.println("[mcrepl] warning: " + snapshot.skippedOrigins.size()
                    + " non-path target classpath origins cannot be used for attached compilation; "
                    + "snapshot=" + snapshot.abiKey);
            }
        } else if ("mojmap".equals(options.sourceNamespace) || "yarn".equals(options.sourceNamespace)
            || "mcp".equals(options.sourceNamespace) || "feather".equals(options.sourceNamespace)) {
            mapping = MappedSourceProvider.resolve(
                info, options.sourceNamespace, options.minecraftVersion,
                cache, options.offline, options.refresh, options.verbose);
            compileClasspath.addAll(mapping.compileClasspath);
            compileClasspath.addAll(options.classpath);
        } else {
            throw new IllegalArgumentException(
                "source namespace " + options.sourceNamespace
                    + " is not implemented yet; use runtime, mojmap, yarn, mcp, or feather");
        }

        Path temporary = Files.createTempDirectory("mcrepl-prepare-");
        try {
            File compilationSource = universal == null
                ? options.source : universal.materialize(temporary.resolve("specialized-source"));
            if (mapping == null) {
                CompileClasspath.validateUserClasspath(
                    snapshot.targetClasspath, snapshot.userClasspath);
            } else {
                CompileClasspath.validateUserClasspath(
                    mapping.compileClasspath, options.classpath);
            }
            MixinFrontend.addCompilerClasspath(compileClasspath);
            File output = temporary.resolve("classes").toFile();
            SubmissionCompiler.Result prepared = SubmissionCompiler.compile(
                compilationSource,
                options.className,
                compileClasspath,
                output,
                targetJava,
                options.release,
                options.javac,
                mapping);
            SourceCompiler.Result compiled = prepared.compiler;
            String entryClass = prepared.entryClass;
            byte[] archive = SubmissionArchive.pack(prepared.classes, prepared.resources);
            String hash = sha256(archive);
            report(options, compiled, targetJava, archive.length, hash,
                prepared.resources.size(), prepared.sourceSha256,
                compileClasspath, mapping, snapshot);
            return new Prepared(
                options,
                targetJava,
                compiled,
                entryClass,
                ExecutionModes.declared(prepared.classes.get(entryClass)),
                archive,
                hash,
                prepared.resources.size(),
                prepared.sourceSha256,
                prepared.requirements,
                mapping,
                snapshot);
        } finally {
            deleteTree(temporary);
        }
    }

    static String execute(Prepared prepared, boolean replace) throws Exception {
        return execute(prepared, replace, null);
    }

    /** {@code installedMode} is the lane of an already-inspected installed generation, if known. */
    static String execute(Prepared prepared, boolean replace, String installedMode) throws Exception {
        Map<String, Object> target = Json.decodeObject(
            Main.request(prepared.options.pid, "GET", "/target", null));
        CapabilityNegotiation.ensure(
            prepared.options.pid, prepared.requirements, target);
        String mode = ExecutionModes.select(
            prepared.options.pid, prepared.entryClass, prepared.options.mode,
            prepared.declaredMode, replace, installedMode);
        String path = "/exec?class=" + Main.encode(prepared.entryClass)
            + "&method=run"
            + "&mode=" + Main.encode(mode)
            + (replace ? "&replace=true" : "");
        return Main.submitArchive(prepared.options.pid, path, prepared.archive);
    }

    private static void write(Prepared prepared) throws Exception {
        Options options = prepared.options;
        writeAtomically(options.output.toPath(), prepared.archive);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        result.put("output", options.output.getCanonicalPath());
        result.put("entryClass", prepared.entryClass);
        result.put("sourceNamespace", options.sourceNamespace);
        result.put("targetJavaFeature", Integer.valueOf(prepared.targetJava));
        result.put("compiler", prepared.compiled.compilerIdentity);
        result.put("release", Integer.valueOf(prepared.compiled.release));
        result.put("classCount", Integer.valueOf(prepared.compiled.classes.size()));
        result.put("resourceCount", Integer.valueOf(prepared.resourceCount));
        result.put("sourceSha256", prepared.sourceSha256);
        result.put("archiveBytes", Integer.valueOf(prepared.archive.length));
        result.put("sha256", prepared.archiveSha256);
        if (prepared.mapping != null) result.put("mappingProfile", prepared.mapping.report);
        if (prepared.snapshot != null) {
            result.put("targetSnapshot", prepared.snapshot.abiKey);
            result.put("targetSnapshotFile", prepared.snapshot.file.getCanonicalPath());
        }
        System.out.println(Json.encode(result));
    }

    private static void report(
        Options options,
        SourceCompiler.Result compiled,
        int targetJava,
        int archiveBytes,
        String hash,
        int resourceCount,
        String sourceSha256,
        List<File> compileClasspath,
        MappedSourceProvider.Resolution mapping,
        AttachedTargetSnapshot.Snapshot snapshot) {
        System.err.println("[mcrepl] prepared sourceNamespace=" + options.sourceNamespace
            + " targetJava=" + targetJava
            + " compiler=\"" + compiled.compilerIdentity + "\""
            + " release=" + compiled.release
            + " classes=" + compiled.classes.size()
            + " resources=" + resourceCount
            + " archiveBytes=" + archiveBytes
            + " sha256=" + hash
            + " sourceSha256=" + sourceSha256);
        if (snapshot != null) {
            System.err.println("[mcrepl] targetSnapshot=" + snapshot.abiKey
                + " file=" + snapshot.file
                + " targetClasspath=" + snapshot.targetClasspath.size()
                + " userClasspath=" + snapshot.userClasspath.size()
                + " reusedHashes=" + snapshot.reusedEntries);
        }
        if (options.verbose) {
            System.err.println("[mcrepl] compilerOptions=" + compiled.options);
            System.err.println("[mcrepl] classpath=" + compileClasspath);
            System.err.println("[mcrepl] classes=" + compiled.classes.keySet());
            if (mapping != null) System.err.println("[mcrepl] mappingProfile=" + Json.encode(mapping.report));
        }
    }

    private static int number(Object value, String label) {
        if (!(value instanceof Number)) throw new IllegalArgumentException(label + " is absent or invalid");
        return ((Number) value).intValue();
    }

    static String sha256(byte[] bytes) throws Exception {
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

    static final class Options {
        String pid;
        File source;
        /** Explicit --mode, or null to use @ReplMode / the installed lane / async. */
        String mode;
        String className;
        String sourceNamespace = "runtime";
        boolean sourceNamespaceExplicit;
        final List<File> classpath = new ArrayList<File>();
        File javac;
        Integer release;
        File output;
        String minecraftVersion;
        File cache;
        boolean offline;
        boolean refresh;
        boolean verbose;
        boolean replace;

        static Options parse(String[] arguments, boolean execute) throws IOException {
            return parse(arguments, execute, execute ? "run" : "prepare");
        }

        static Options parse(String[] arguments, boolean execute, String command) throws IOException {
            if (arguments.length < 2) {
                throw new IllegalArgumentException(
                    command + " requires <pid|+> <source.java>");
            }
            Options result = new Options();
            result.pid = arguments[0];
            result.source = new File(arguments[1]).getCanonicalFile();
            for (String argument : Arrays.copyOfRange(arguments, 2, arguments.length)) {
                if (argument.startsWith("--mode=")) {
                    if (!execute) {
                        throw new IllegalArgumentException("--mode applies to run or toggle, not prepare");
                    }
                    result.mode = argument.substring(7);
                } else if (argument.startsWith("--class=")) result.className = argument.substring(8);
                else if (argument.startsWith("--source-namespace=")) {
                    result.sourceNamespace = argument.substring("--source-namespace=".length());
                    result.sourceNamespaceExplicit = true;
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
                    if (execute) {
                        throw new IllegalArgumentException("--out applies to prepare, not " + command);
                    }
                    result.output = new File(argument.substring(6)).getCanonicalFile();
                } else if (argument.startsWith("--minecraft=")) {
                    result.minecraftVersion = argument.substring("--minecraft=".length());
                } else if (argument.startsWith("--cache=")) {
                    result.cache = new File(argument.substring("--cache=".length())).getCanonicalFile();
                } else if ("--offline".equals(argument)) result.offline = true;
                else if ("--refresh".equals(argument)) result.refresh = true;
                else if ("--verbose".equals(argument)) result.verbose = true;
                else if ("--replace".equals(argument)) {
                    if (!"run".equals(command)) {
                        throw new IllegalArgumentException("--replace applies to run, not " + command);
                    }
                    result.replace = true;
                }
                else throw new IllegalArgumentException("unknown source option: " + argument);
            }
            if (!result.source.isFile()) throw new IllegalArgumentException("source not found: " + result.source);
            if (result.mode != null) ExecutionModes.require(result.mode);
            if (!execute && result.output == null) {
                throw new IllegalArgumentException("prepare requires --out=<submission.zip>");
            }
            if (result.offline && result.refresh) {
                throw new IllegalArgumentException("--offline and --refresh cannot be used together");
            }
            return result;
        }
    }

    static final class Prepared {
        final Options options;
        final int targetJava;
        final SourceCompiler.Result compiled;
        final String entryClass;
        final String declaredMode;
        final byte[] archive;
        final String archiveSha256;
        final int resourceCount;
        final String sourceSha256;
        final ExecutionRequirements requirements;
        final MappedSourceProvider.Resolution mapping;
        final AttachedTargetSnapshot.Snapshot snapshot;

        private Prepared(
            Options options,
            int targetJava,
            SourceCompiler.Result compiled,
            String entryClass,
            String declaredMode,
            byte[] archive,
            String archiveSha256,
            int resourceCount,
            String sourceSha256,
            ExecutionRequirements requirements,
            MappedSourceProvider.Resolution mapping,
            AttachedTargetSnapshot.Snapshot snapshot) {
            this.options = options;
            this.targetJava = targetJava;
            this.compiled = compiled;
            this.entryClass = entryClass;
            this.declaredMode = declaredMode;
            this.archive = archive;
            this.archiveSha256 = archiveSha256;
            this.resourceCount = resourceCount;
            this.sourceSha256 = sourceSha256;
            this.requirements = requirements;
            this.mapping = mapping;
            this.snapshot = snapshot;
        }
    }
}
