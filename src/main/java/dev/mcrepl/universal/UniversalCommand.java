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
import java.util.Locale;
import java.util.Map;

/** Launchless full-catalog universal source checker and bundle builder. */
final class UniversalCommand {
    private UniversalCommand() {}

    static void usage(boolean build) {
        String command = build ? "build" : "check";
        System.out.println("Usage: java -jar mcrepl.jar " + command
            + " <source.java>" + (build ? " [--out=<bundle.mcrepl>]" : "") + " [options]");
        System.out.println();
        System.out.println(build
            ? "Compile every declared stable target and write a universal .mcrepl bundle."
            : "Compile and dry-remap every declared stable target without launching Minecraft.");
        System.out.println();
        System.out.println("Options:");
        if (build) {
            System.out.println("  --out=<bundle.mcrepl>  Output; default: source path with .mcrepl extension.");
        } else {
            System.out.println("  --minecraft=<version> Check only one exact Minecraft version across its loaders.");
        }
        System.out.println("  --class=<binary-name>  Entry class; inferred from the source file by default.");
        System.out.println("  --javac=<path>         External javac executable.");
        System.out.println("  --cache=<directory>    Mapping/artifact cache directory.");
        System.out.println("  --offline              Forbid mapping/artifact downloads.");
        System.out.println("  --refresh              Refresh remote provider references; conflicts with --offline.");
        System.out.println("  --verbose              Print compiler, class, and mapping details per target.");
        System.out.println();
        System.out.println("The source's closed @ReplTarget selects from mcREPL's built-in stable-release catalog.");
        System.out.println("Optional <name>/src Java sidecars and <name>/resources files join the same source graph.");
        System.out.println("@SourceMapping selects source names per target. runtime is attached-only and is rejected here.");
        System.out.println("This authoring command requires a JDK; running the resulting bundle does not.");
    }

    static void run(String[] arguments, boolean build) throws Exception {
        Options options = Options.parse(arguments, build);
        SourceGraph sourceGraph = SourceGraph.discover(options.source);
        UniversalSource universal = null;
        Map<String, UniversalSource> parsedSources = new LinkedHashMap<String, UniversalSource>();
        for (SourceGraph.SourceUnit source : sourceGraph.sources) {
            String text = new String(source.bytes, StandardCharsets.UTF_8);
            UniversalSource parsed = source.entry
                ? UniversalSource.parse(source.path, text)
                : UniversalSource.parseSidecar(source.path, text);
            parsedSources.put(source.path, parsed);
            if (source.entry) universal = parsed;
        }
        if (universal == null) throw new IllegalArgumentException("source graph has no entry source");
        ReleaseCatalog catalog = ReleaseCatalog.load();
        List<ReleaseCatalog.Target> targets = catalog.matching(universal.descriptor());
        if (options.minecraftVersion != null) {
            List<ReleaseCatalog.Target> filtered = new ArrayList<ReleaseCatalog.Target>();
            for (ReleaseCatalog.Target target : targets) {
                if (options.minecraftVersion.equals(target.minecraftVersion)) filtered.add(target);
            }
            targets = filtered;
            if (targets.isEmpty()) {
                throw new IllegalArgumentException("no declared stable target for Minecraft "
                    + options.minecraftVersion);
            }
        }
        ArtifactCache cache = new ArtifactCache(
            options.cache == null ? ArtifactCache.defaultRoot() : options.cache);
        Path temporary = Files.createTempDirectory("mcrepl-universal-");
        List<UniversalBundle.Variant> variants = new ArrayList<UniversalBundle.Variant>();
        int classCount = 0;
        long classBytes = 0L;
        long resourceBytes = 0L;
        try {
            for (int index = 0; index < targets.size(); index++) {
                ReleaseCatalog.Target target = targets.get(index);
                UniversalSource.Specialized specialized = universal.specialize(target.sourceTarget());
                if ("runtime".equals(specialized.sourceMapping)) {
                    throw targetFailure(target,
                        "source mapping runtime is instance-attached only; select mojmap, yarn, mcp, or feather");
                }
                System.err.println("[mcrepl] [" + (index + 1) + '/' + targets.size() + "] "
                    + target.selector() + " sourceMapping=" + specialized.sourceMapping);
                try {
                    MappedSourceProvider.Resolution mapping = MappedSourceProvider.resolve(
                        target.targetInfo(), specialized.sourceMapping, target.minecraftVersion,
                        cache, options.offline, options.refresh, options.verbose);
                    CompileClasspath.validateProviderClasspath(
                        mapping.compileClasspath, java.util.Collections.<File>emptyList());
                    List<File> compilerClasspath = new ArrayList<File>(mapping.compileClasspath);
                    MixinFrontend.addCompilerClasspath(compilerClasspath);

                    Path targetDirectory = temporary.resolve(String.format(
                        Locale.ROOT, "target-%05d", Integer.valueOf(index)));
                    Path sourceDirectory = targetDirectory.resolve("source");
                    Files.createDirectories(sourceDirectory);
                    String base = options.source.getName().substring(
                        0, options.source.getName().length() - ".java".length());
                    File specializedFile = null;
                    for (SourceGraph.SourceUnit source : sourceGraph.sources) {
                        UniversalSource.Specialized unit =
                            parsedSources.get(source.path).specialize(target.sourceTarget());
                        Path output;
                        if (source.entry) {
                            output = sourceDirectory.resolve(options.source.getName());
                            specializedFile = output.toFile();
                        } else {
                            output = sourceDirectory.resolve(base).resolve(source.path);
                        }
                        Files.createDirectories(output.getParent());
                        Files.write(output, unit.source.getBytes(StandardCharsets.UTF_8));
                    }
                    for (Map.Entry<String, byte[]> resource : sourceGraph.resources.entrySet()) {
                        Path output = sourceDirectory.resolve(base).resolve("resources")
                            .resolve(resource.getKey().replace('/', File.separatorChar));
                        Files.createDirectories(output.getParent());
                        Files.write(output, resource.getValue());
                    }
                    if (specializedFile == null) {
                        throw new IllegalArgumentException("specialization produced no entry source");
                    }
                    SubmissionCompiler.Result prepared = SubmissionCompiler.compile(
                        specializedFile,
                        options.className,
                        compilerClasspath,
                        targetDirectory.resolve("classes").toFile(),
                        target.javaFeature,
                        Integer.valueOf(target.javaFeature),
                        options.javac,
                        mapping);
                    SubmissionArchive.pack(prepared.classes, prepared.resources);
                    classCount += prepared.classes.size();
                    for (byte[] bytes : prepared.classes.values()) classBytes += bytes.length;
                    for (byte[] bytes : prepared.resources.values()) resourceBytes += bytes.length;
                    if (build) {
                        Map<String, Object> provenance = target.provenance(
                            specialized.sourceMapping, mapping.report);
                        provenance.put("compiler", prepared.compiler.compilerIdentity);
                        provenance.put("javaRelease", Integer.valueOf(prepared.compiler.release));
                        variants.add(new UniversalBundle.Variant(
                            target.minecraftVersion,
                            target.loader,
                            target.side,
                            target.runtimeNamespace,
                            prepared.compiler.release,
                            prepared.entryClass,
                            prepared.classes,
                            prepared.resources,
                            prepared.requirements,
                            provenance));
                    }
                    if (options.verbose) {
                        System.err.println("[mcrepl] compiler=\"" + prepared.compiler.compilerIdentity
                            + "\" release=" + prepared.compiler.release
                            + " classes=" + prepared.classes.keySet());
                        System.err.println("[mcrepl] mappingProfile=" + Json.encode(mapping.report));
                    }
                } catch (Exception failure) {
                    throw targetFailure(target, failure.getMessage(), failure);
                }
            }

            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("ok", Boolean.TRUE);
            result.put("command", build ? "build" : "check");
            result.put("source", options.source.getCanonicalPath());
            result.put("sourceSha256", sourceGraph.sha256);
            result.put("catalogIdentity", catalog.identity);
            result.put("targetCount", Integer.valueOf(targets.size()));
            result.put("compiledClassCount", Integer.valueOf(classCount));
            result.put("compiledClassBytes", Long.valueOf(classBytes));
            result.put("resourceCount", Integer.valueOf(sourceGraph.resources.size()));
            result.put("compiledResourceBytes", Long.valueOf(resourceBytes));
            if (build) {
                byte[] bundle = UniversalBundle.pack(
                    sourceGraph.sha256, catalog.identity, variants);
                writeAtomically(options.output.toPath(), bundle);
                result.put("output", options.output.getCanonicalPath());
                result.put("bundleBytes", Integer.valueOf(bundle.length));
                result.put("bundleSha256", sha256(bundle));
            }
            System.out.println(Json.encode(result));
        } finally {
            deleteTree(temporary);
        }
    }

    private static IllegalArgumentException targetFailure(
        ReleaseCatalog.Target target,
        String message) {
        return targetFailure(target, message, null);
    }

    private static IllegalArgumentException targetFailure(
        ReleaseCatalog.Target target,
        String message,
        Throwable cause) {
        String detail = message == null || message.trim().isEmpty()
            ? cause == null ? "unknown failure" : cause.getClass().getSimpleName()
            : message;
        return new IllegalArgumentException("universal target " + target.selector() + " failed: " + detail, cause);
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder result = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            result.append(String.format(Locale.ROOT, "%02x", Integer.valueOf(value & 0xff)));
        }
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
                Files.move(temporary, absolute,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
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
        } catch (IOException failure) {
            System.err.println("[mcrepl] warning: cannot remove universal build directory "
                + root + ": " + failure.getMessage());
        }
    }

    private static final class Options {
        File source;
        File output;
        String className;
        File javac;
        File cache;
        String minecraftVersion;
        boolean offline;
        boolean refresh;
        boolean verbose;

        static Options parse(String[] arguments, boolean build) throws IOException {
            if (arguments.length < 1) {
                throw new IllegalArgumentException((build ? "build" : "check") + " requires <source.java>");
            }
            Options result = new Options();
            result.source = new File(arguments[0]).getCanonicalFile();
            for (String argument : Arrays.copyOfRange(arguments, 1, arguments.length)) {
                if (argument.startsWith("--out=")) {
                    if (!build) throw new IllegalArgumentException("--out applies to build, not check");
                    result.output = new File(argument.substring(6)).getCanonicalFile();
                } else if (argument.startsWith("--class=")) {
                    result.className = argument.substring(8);
                } else if (argument.startsWith("--javac=")) {
                    result.javac = new File(argument.substring(8)).getCanonicalFile();
                } else if (argument.startsWith("--cache=")) {
                    result.cache = new File(argument.substring(8)).getCanonicalFile();
                } else if (argument.startsWith("--minecraft=")) {
                    if (build) throw new IllegalArgumentException("--minecraft applies to check, not build");
                    result.minecraftVersion = argument.substring("--minecraft=".length());
                    if (result.minecraftVersion.trim().isEmpty()) {
                        throw new IllegalArgumentException("--minecraft requires an exact version");
                    }
                } else if ("--offline".equals(argument)) {
                    result.offline = true;
                } else if ("--refresh".equals(argument)) {
                    result.refresh = true;
                } else if ("--verbose".equals(argument)) {
                    result.verbose = true;
                } else {
                    throw new IllegalArgumentException("unknown universal source option: " + argument);
                }
            }
            if (!result.source.isFile() || !result.source.getName().endsWith(".java")) {
                throw new IllegalArgumentException("source is not a .java file: " + result.source);
            }
            if (result.offline && result.refresh) {
                throw new IllegalArgumentException("--offline and --refresh cannot be used together");
            }
            if (build && result.output == null) result.output = defaultOutput(result.source);
            return result;
        }

        private static File defaultOutput(File source) throws IOException {
            String name = source.getName();
            String base = name.substring(0, name.length() - ".java".length());
            return new File(source.getParentFile(), base + ".mcrepl").getCanonicalFile();
        }
    }
}
