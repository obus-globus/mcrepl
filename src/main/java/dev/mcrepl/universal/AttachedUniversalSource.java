package dev.mcrepl.universal;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Specializes an annotated universal source graph for one attached target. */
final class AttachedUniversalSource {
    private static final Pattern REPL_TARGET_IMPORT = Pattern.compile(
        "(?m)^\\s*import\\s+dev\\.mcrepl\\.api\\.ReplTarget\\s*;");

    private AttachedUniversalSource() {}

    static Plan detect(File source, Map<String, Object> info) throws Exception {
        SourceGraph graph = SourceGraph.discover(source);
        SourceGraph.SourceUnit entry = null;
        for (SourceGraph.SourceUnit unit : graph.sources) {
            if (unit.entry) {
                entry = unit;
                break;
            }
        }
        if (entry == null) throw new IllegalArgumentException("source graph has no entry source");
        String entryText = new String(entry.bytes, StandardCharsets.UTF_8);
        if (!REPL_TARGET_IMPORT.matcher(entryText).find()) return null;

        UniversalSource parsedEntry = null;
        Map<String, UniversalSource> parsed = new LinkedHashMap<String, UniversalSource>();
        for (SourceGraph.SourceUnit unit : graph.sources) {
            String text = new String(unit.bytes, StandardCharsets.UTF_8);
            UniversalSource sourceUnit = unit.entry
                ? UniversalSource.parse(unit.path, text)
                : UniversalSource.parseSidecar(unit.path, text);
            parsed.put(unit.path, sourceUnit);
            if (unit.entry) parsedEntry = sourceUnit;
        }
        if (parsedEntry == null) throw new IllegalArgumentException("source graph has no entry source");

        UniversalSource.Target target = attachedTarget(info);
        UniversalSource.Specialized entrySpecialization = parsedEntry.specialize(target);
        return new Plan(graph, parsed, target, entrySpecialization.sourceMapping);
    }

    private static UniversalSource.Target attachedTarget(Map<String, Object> info) {
        Object rawTarget = info.get("target");
        if (!(rawTarget instanceof Map)) {
            throw new IllegalArgumentException(
                "attached target identity is absent; cannot specialize @ReplTarget source");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> target = (Map<String, Object>) rawTarget;
        return new UniversalSource.Target(
            required(target, "minecraftVersion"),
            required(target, "loader"),
            required(target, "distributionSide"));
    }

    private static String required(Map<String, Object> source, String key) {
        Object value = source.get(key);
        if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
            throw new IllegalArgumentException(
                "attached target " + key + " is absent; cannot specialize @ReplTarget source");
        }
        return (String) value;
    }

    static final class Plan {
        final SourceGraph graph;
        final Map<String, UniversalSource> parsed;
        final UniversalSource.Target target;
        final String sourceMapping;

        Plan(
            SourceGraph graph,
            Map<String, UniversalSource> parsed,
            UniversalSource.Target target,
            String sourceMapping) {
            this.graph = graph;
            this.parsed = parsed;
            this.target = target;
            this.sourceMapping = sourceMapping;
        }

        File materialize(Path root) throws Exception {
            Files.createDirectories(root);
            String fileName = graph.entryFile.getName();
            String base = fileName.substring(0, fileName.length() - ".java".length());
            File specializedEntry = null;
            for (SourceGraph.SourceUnit unit : graph.sources) {
                UniversalSource.Specialized specialized = parsed.get(unit.path).specialize(target);
                Path output;
                if (unit.entry) {
                    output = root.resolve(fileName);
                    specializedEntry = output.toFile();
                } else {
                    output = root.resolve(base).resolve(unit.path);
                }
                Files.createDirectories(output.getParent());
                Files.write(output, specialized.source.getBytes(StandardCharsets.UTF_8));
            }
            for (Map.Entry<String, byte[]> resource : graph.resources.entrySet()) {
                Path output = root.resolve(base).resolve("resources")
                    .resolve(resource.getKey().replace('/', File.separatorChar));
                Files.createDirectories(output.getParent());
                Files.write(output, resource.getValue());
            }
            if (specializedEntry == null) {
                throw new IllegalArgumentException("specialization produced no entry source");
            }
            return specializedEntry;
        }
    }
}
