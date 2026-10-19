package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.objectweb.asm.ClassReader;

/** Shared compile-and-remap pipeline for attached and universal source workflows. */
final class SubmissionCompiler {
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");

    private SubmissionCompiler() {}

    static Result compile(
        File source,
        String requestedEntryClass,
        List<File> classpath,
        File outputDirectory,
        int targetJavaFeature,
        Integer requestedRelease,
        File javac,
        MappedSourceProvider.Resolution mapping) throws Exception {
        SourceGraph graph = SourceGraph.discover(source);
        SourceGraph.Materialized materialized =
            graph.materialize(outputDirectory.toPath().resolve(".mcrepl-sources"));
        SourceCompiler.Result compiled = SourceCompiler.compile(
            materialized.sourceFiles,
            classpath,
            outputDirectory,
            targetJavaFeature,
            requestedRelease,
            javac);
        String entryClass = requestedEntryClass == null
            ? inferEntryClass(materialized.entryFile)
            : requestedEntryClass;
        if (!compiled.classes.containsKey(entryClass)) {
            throw new IllegalArgumentException(
                "entry class " + entryClass + " was not produced; classes=" + compiled.classes.keySet());
        }
        Map<String, byte[]> classes = compiled.classes;
        ExecutionRequirements requirements = ExecutionRequirements.fromClasses(classes);
        Set<String> staticHandlers = Collections.emptySet();
        if (requirements.mixinApi > 0) {
            MixinCompileValidator.Validation validation =
                MixinCompileValidator.validate(classes, classpath);
            staticHandlers = validation.staticHandlers;
            requirements = new ExecutionRequirements(
                requirements.instrumentation, validation.mixinApi, requirements.managedLifecycle);
        }
        if (mapping != null) {
            for (MappedSourceProvider.Stage stage : mapping.stages) {
                ClassHierarchy hierarchy = ClassHierarchy.fromJar(stage.sourceHierarchyJar);
                hierarchy.addAll(classes.values());
                NameMappings.View remapper = stage.mappings.namedToObfuscated(hierarchy);
                classes = remap(classes, remapper, staticHandlers);
                entryClass = binary(remapper.map(internal(entryClass)));
                // The first stage writes resolved static targets into the selectors themselves.
                staticHandlers = Collections.emptySet();
            }
        }
        if (!classes.containsKey(entryClass)) {
            throw new IllegalArgumentException(
                "mapped entry class " + entryClass + " was not produced; classes=" + classes.keySet());
        }
        return new Result(
            classes, graph.resources, entryClass, compiled, requirements, graph.sha256);
    }

    static String inferEntryClass(File source) throws IOException {
        String text = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
        Matcher matcher = PACKAGE.matcher(text);
        String packageName = matcher.find() ? matcher.group(1) : "";
        String fileName = source.getName();
        String simpleName = fileName.substring(0, fileName.length() - ".java".length());
        return packageName.isEmpty() ? simpleName : packageName + '.' + simpleName;
    }

    private static Map<String, byte[]> remap(
        Map<String, byte[]> classes,
        NameMappings.View remapper,
        Set<String> staticHandlers) {
        Map<String, byte[]> result = new LinkedHashMap<String, byte[]>();
        for (byte[] original : classes.values()) {
            byte[] selectors = MixinSelectorRemapper.remap(original, remapper, staticHandlers);
            byte[] mapped = remapper.remap(selectors);
            String name = binary(new ClassReader(mapped).getClassName());
            if (result.put(name, mapped) != null) {
                throw new IllegalArgumentException("mapped submission class collision: " + name);
            }
        }
        return result;
    }

    private static String internal(String binaryName) {
        return binaryName.replace('.', '/');
    }

    private static String binary(String internalName) {
        return internalName.replace('/', '.');
    }

    static final class Result {
        final Map<String, byte[]> classes;
        final Map<String, byte[]> resources;
        final String entryClass;
        final SourceCompiler.Result compiler;
        final ExecutionRequirements requirements;
        final String sourceSha256;

        Result(
            Map<String, byte[]> classes,
            Map<String, byte[]> resources,
            String entryClass,
            SourceCompiler.Result compiler,
            ExecutionRequirements requirements,
            String sourceSha256) {
            this.classes = classes;
            this.resources = resources;
            this.entryClass = entryClass;
            this.compiler = compiler;
            this.requirements = requirements;
            this.sourceSha256 = sourceSha256;
        }
    }
}
