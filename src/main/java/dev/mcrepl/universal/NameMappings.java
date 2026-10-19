package dev.mcrepl.universal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.RecordComponentVisitor;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.AnnotationRemapper;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.FieldRemapper;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.RecordComponentRemapper;
import org.objectweb.asm.commons.Remapper;

/** Bidirectional class/member mappings parsed from Mojang ProGuard or Fabric Tiny files. */
final class NameMappings {
    /** Sentinel for a reverse member mapping that cannot be reconstructed bijectively. */
    private static final String AMBIGUOUS = "\u0000";

    private final Map<String, String> namedToObfuscatedClasses;
    private final Map<String, String> obfuscatedToNamedClasses;
    private final Map<MemberKey, String> namedToObfuscatedFields;
    private final Map<MemberKey, String> obfuscatedToNamedFields;
    private final Map<MemberKey, String> namedToObfuscatedMethods;
    private final Map<MemberKey, String> obfuscatedToNamedMethods;

    private NameMappings(
        Map<String, String> namedToObfuscatedClasses,
        Map<String, String> obfuscatedToNamedClasses,
        Map<MemberKey, String> namedToObfuscatedFields,
        Map<MemberKey, String> obfuscatedToNamedFields,
        Map<MemberKey, String> namedToObfuscatedMethods,
        Map<MemberKey, String> obfuscatedToNamedMethods) {
        this.namedToObfuscatedClasses = namedToObfuscatedClasses;
        this.obfuscatedToNamedClasses = obfuscatedToNamedClasses;
        this.namedToObfuscatedFields = namedToObfuscatedFields;
        this.obfuscatedToNamedFields = obfuscatedToNamedFields;
        this.namedToObfuscatedMethods = namedToObfuscatedMethods;
        this.obfuscatedToNamedMethods = obfuscatedToNamedMethods;
    }

    static NameMappings parseMojang(Path file) throws IOException {
        return parseMojang(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
    }

    static NameMappings identity() {
        return new NameMappings(
            new LinkedHashMap<String, String>(),
            new LinkedHashMap<String, String>(),
            new LinkedHashMap<MemberKey, String>(),
            new LinkedHashMap<MemberKey, String>(),
            new LinkedHashMap<MemberKey, String>(),
            new LinkedHashMap<MemberKey, String>());
    }

    static NameMappings parseMojang(String text) {
        Map<String, String> classes = new LinkedHashMap<String, String>();
        List<RawMember> members = new ArrayList<RawMember>();
        String owner = null;
        String[] lines = text.split("\\r?\\n");
        for (int lineNumber = 0; lineNumber < lines.length; lineNumber++) {
            String raw = lines[lineNumber];
            if (raw.trim().isEmpty() || raw.startsWith("#")) continue;
            if (!Character.isWhitespace(raw.charAt(0))) {
                String line = raw.trim();
                if (!line.endsWith(":")) throw bad(lineNumber, "invalid class mapping");
                int arrow = line.indexOf(" -> ");
                if (arrow < 1) throw bad(lineNumber, "class mapping has no arrow");
                String named = internal(line.substring(0, arrow).trim());
                String obfuscated = internal(line.substring(arrow + 4, line.length() - 1).trim());
                putUnique(classes, named, obfuscated, "class");
                owner = named;
                continue;
            }
            if (owner == null) throw bad(lineNumber, "member before class mapping");
            String line = stripLineRange(raw.trim());
            int arrow = line.lastIndexOf(" -> ");
            if (arrow < 1) throw bad(lineNumber, "member mapping has no arrow");
            String left = stripTrailingLineRange(line.substring(0, arrow).trim());
            String obfuscatedName = line.substring(arrow + 4).trim();
            int open = left.indexOf('(');
            if (open >= 0) {
                int close = left.lastIndexOf(')');
                int nameSpace = left.lastIndexOf(' ', open);
                if (close < open || nameSpace < 1) throw bad(lineNumber, "invalid method mapping");
                String returnType = left.substring(0, nameSpace).trim();
                String namedName = left.substring(nameSpace + 1, open).trim();
                String arguments = left.substring(open + 1, close).trim();
                members.add(RawMember.method(owner, namedName, obfuscatedName, returnType, arguments));
            } else {
                int nameSpace = left.lastIndexOf(' ');
                if (nameSpace < 1) throw bad(lineNumber, "invalid field mapping");
                members.add(RawMember.field(
                    owner,
                    left.substring(nameSpace + 1).trim(),
                    obfuscatedName,
                    left.substring(0, nameSpace).trim()));
            }
        }

        Map<String, String> inverseClasses = invert(classes, "class");
        Map<MemberKey, String> forwardFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> forwardMethods = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseMethods = new LinkedHashMap<MemberKey, String>();
        for (RawMember member : members) {
            String namedDescriptor = member.descriptor(classes, false);
            String obfuscatedDescriptor = member.descriptor(classes, true);
            String obfuscatedOwner = mapClass(classes, member.owner);
            MemberKey namedKey = new MemberKey(member.owner, member.namedName, namedDescriptor);
            MemberKey obfuscatedKey = new MemberKey(obfuscatedOwner, member.obfuscatedName, obfuscatedDescriptor);
            if (member.method) {
                putUnique(forwardMethods, namedKey, member.obfuscatedName, "method");
                putUnique(inverseMethods, obfuscatedKey, member.namedName, "method");
            } else {
                putUnique(forwardFields, namedKey, member.obfuscatedName, "field");
                putUnique(inverseFields, obfuscatedKey, member.namedName, "field");
            }
        }
        return new NameMappings(
            classes, inverseClasses, forwardFields, inverseFields, forwardMethods, inverseMethods);
    }

    static NameMappings parseTinyV1(Path file) throws IOException {
        return parseTinyV1(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
    }

    /** Parses the official-to-runtime two-namespace Tiny v1 files published by Fabric. */
    static NameMappings parseTinyV1(String text) {
        String[] lines = text.split("\\r?\\n");
        if (lines.length == 0) throw bad(0, "empty Tiny mapping");
        String[] header = lines[0].split("\\t", -1);
        if (header.length != 3 || !"v1".equals(header[0])
            || !"official".equals(header[1]) || header[2].isEmpty()) {
            throw bad(0, "expected Tiny v1 official-to-runtime header");
        }

        Map<String, String> classes = new LinkedHashMap<String, String>();
        List<TinyMember> members = new ArrayList<TinyMember>();
        for (int lineNumber = 1; lineNumber < lines.length; lineNumber++) {
            String raw = lines[lineNumber];
            if (raw.isEmpty() || raw.startsWith("#")) continue;
            String[] columns = raw.split("\\t", -1);
            if (columns.length == 3 && "CLASS".equals(columns[0])) {
                requireTiny(columns[1], lineNumber, "class source name");
                requireTiny(columns[2], lineNumber, "class target name");
                putUnique(classes, columns[1], columns[2], "class");
            } else if (columns.length == 5
                && ("FIELD".equals(columns[0]) || "METHOD".equals(columns[0]))) {
                for (int column = 1; column < columns.length; column++) {
                    requireTiny(columns[column], lineNumber, "member column " + column);
                }
                members.add(new TinyMember(
                    "METHOD".equals(columns[0]), columns[1], columns[2], columns[3], columns[4]));
            } else {
                throw bad(lineNumber, "invalid Tiny v1 entry");
            }
        }

        Map<String, String> inverseClasses = invert(classes, "class");
        Map<MemberKey, String> forwardFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> forwardMethods = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseMethods = new LinkedHashMap<MemberKey, String>();
        for (TinyMember member : members) {
            String targetOwner = mapClass(classes, member.owner);
            String targetDescriptor = mapDescriptor(member.descriptor, classes);
            MemberKey sourceKey = new MemberKey(member.owner, member.sourceName, member.descriptor);
            MemberKey targetKey = new MemberKey(targetOwner, member.targetName, targetDescriptor);
            if (member.method) {
                putUnique(forwardMethods, sourceKey, member.targetName, "method");
                putUnique(inverseMethods, targetKey, member.sourceName, "method");
            } else {
                putUnique(forwardFields, sourceKey, member.targetName, "field");
                putUnique(inverseFields, targetKey, member.sourceName, "field");
            }
        }
        return new NameMappings(
            classes, inverseClasses, forwardFields, inverseFields, forwardMethods, inverseMethods);
    }

    /** Parses class/member names from two selected namespaces in a Tiny v2 mapping. */
    static NameMappings parseTinyV2(String text, String sourceNamespace, String targetNamespace) {
        String[] lines = text.split("\\r?\\n");
        if (lines.length == 0) throw bad(0, "empty Tiny mapping");
        String[] header = lines[0].split("\\t", -1);
        if (header.length < 5 || !"tiny".equals(header[0]) || !"2".equals(header[1])) {
            throw bad(0, "expected Tiny v2 header");
        }
        int namespaceCount = header.length - 3;
        int sourceIndex = namespaceIndex(header, sourceNamespace);
        int targetIndex = namespaceIndex(header, targetNamespace);
        if (sourceIndex == targetIndex) return identity();

        Map<String, String> baseToSource = new LinkedHashMap<String, String>();
        Map<String, String> baseToTarget = new LinkedHashMap<String, String>();
        Map<String, String> classes = new LinkedHashMap<String, String>();
        List<TinyMember> members = new ArrayList<TinyMember>();
        String baseOwner = null;
        for (int lineNumber = 1; lineNumber < lines.length; lineNumber++) {
            String raw = lines[lineNumber];
            if (raw.isEmpty()) continue;
            String[] columns = raw.split("\\t", -1);
            if ("c".equals(columns[0])) {
                if (columns.length != namespaceCount + 1) {
                    throw bad(lineNumber, "invalid Tiny v2 class entry");
                }
                baseOwner = requireTiny(columns[1], lineNumber, "base class name");
                String source = tinyName(columns, 1, sourceIndex);
                String target = tinyName(columns, 1, targetIndex);
                putUnique(baseToSource, baseOwner, source, "source class");
                putUnique(baseToTarget, baseOwner, target, "target class");
                putUnique(classes, source, target, "class");
            } else if (columns.length > 1 && columns[0].isEmpty()
                && ("f".equals(columns[1]) || "m".equals(columns[1]))) {
                if (baseOwner == null) throw bad(lineNumber, "Tiny v2 member before class");
                if (columns.length != namespaceCount + 3) {
                    throw bad(lineNumber, "invalid Tiny v2 member entry");
                }
                String descriptor = requireTiny(columns[2], lineNumber, "member descriptor");
                String source = tinyName(columns, 3, sourceIndex);
                String target = tinyName(columns, 3, targetIndex);
                members.add(new TinyMember("m".equals(columns[1]), baseOwner, descriptor, source, target));
            }
            // Parameters, locals, comments, and mapping properties do not affect bytecode names.
        }

        Map<String, String> inverseClasses = invert(classes, "class");
        Map<MemberKey, String> forwardFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> forwardMethods = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseMethods = new LinkedHashMap<MemberKey, String>();
        for (TinyMember member : members) {
            String sourceOwner = mapClass(baseToSource, member.owner);
            String targetOwner = mapClass(baseToTarget, member.owner);
            String sourceDescriptor = mapDescriptor(member.descriptor, baseToSource);
            String targetDescriptor = mapDescriptor(member.descriptor, baseToTarget);
            MemberKey sourceKey = new MemberKey(sourceOwner, member.sourceName, sourceDescriptor);
            MemberKey targetKey = new MemberKey(targetOwner, member.targetName, targetDescriptor);
            if (member.method) {
                putUnique(forwardMethods, sourceKey, member.targetName, "method");
                putUnique(inverseMethods, targetKey, member.sourceName, "method");
            } else {
                putUnique(forwardFields, sourceKey, member.targetName, "field");
                putUnique(inverseFields, targetKey, member.sourceName, "field");
            }
        }
        return new NameMappings(
            classes, inverseClasses, forwardFields, inverseFields, forwardMethods, inverseMethods);
    }

    /** Parses classic SRG source-to-target class/member mappings. */
    static NameMappings parseSrg(String text) {
        Map<String, String> classes = new LinkedHashMap<String, String>();
        List<SrgMember> members = new ArrayList<SrgMember>();
        String[] lines = text.split("\\r?\\n");
        for (int lineNumber = 0; lineNumber < lines.length; lineNumber++) {
            String line = lines[lineNumber].trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("PK:")) continue;
            String[] columns = line.split("\\s+");
            if ("CL:".equals(columns[0]) && columns.length == 3) {
                putUnique(classes,
                    requireSrg(columns[1], lineNumber, "class source"),
                    requireSrg(columns[2], lineNumber, "class target"),
                    "class");
            } else if ("FD:".equals(columns[0]) && columns.length == 3) {
                members.add(SrgMember.field(
                    memberPath(columns[1], lineNumber, "field source"),
                    memberPath(columns[2], lineNumber, "field target")));
            } else if ("MD:".equals(columns[0]) && columns.length == 5) {
                members.add(SrgMember.method(
                    memberPath(columns[1], lineNumber, "method source"),
                    requireSrg(columns[2], lineNumber, "method source descriptor"),
                    memberPath(columns[3], lineNumber, "method target"),
                    requireSrg(columns[4], lineNumber, "method target descriptor")));
            } else {
                throw bad(lineNumber, "invalid SRG entry");
            }
        }

        Map<String, String> inverseClasses = invert(classes, "class");
        Map<MemberKey, String> forwardFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> forwardMethods = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseMethods = new LinkedHashMap<MemberKey, String>();
        for (SrgMember member : members) {
            MemberKey source = new MemberKey(
                member.source.owner, member.source.name, member.sourceDescriptor);
            MemberKey target = new MemberKey(
                member.target.owner, member.target.name, member.targetDescriptor);
            if (member.method) {
                putUnique(forwardMethods, source, member.target.name, "method");
                putInverseOrAmbiguous(inverseMethods, target, member.source.name);
            } else {
                putUnique(forwardFields, source, member.target.name, "field");
                putInverseOrAmbiguous(inverseFields, target, member.source.name);
            }
        }
        return new NameMappings(
            classes, inverseClasses, forwardFields, inverseFields, forwardMethods, inverseMethods);
    }

    /** Parses first-generation TSRG source-to-target mappings (owner implied for members). */
    static NameMappings parseTsrg(String text) {
        Map<String, String> classes = new LinkedHashMap<String, String>();
        List<SrgMember> members = new ArrayList<SrgMember>();
        MemberPath sourceOwner = null;
        MemberPath targetOwner = null;
        String[] lines = text.split("\\r?\\n");
        for (int lineNumber = 0; lineNumber < lines.length; lineNumber++) {
            String raw = lines[lineNumber];
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] columns = line.split("\\s+");
            if (!Character.isWhitespace(raw.charAt(0))) {
                if (columns.length != 2) throw bad(lineNumber, "invalid TSRG class entry");
                String source = requireSrg(columns[0], lineNumber, "class source");
                String target = requireSrg(columns[1], lineNumber, "class target");
                putUnique(classes, source, target, "class");
                sourceOwner = new MemberPath(source, "");
                targetOwner = new MemberPath(target, "");
            } else {
                if (sourceOwner == null || targetOwner == null) {
                    throw bad(lineNumber, "TSRG member before class mapping");
                }
                if (columns.length == 2) {
                    members.add(SrgMember.field(
                        new MemberPath(sourceOwner.owner,
                            requireSrg(columns[0], lineNumber, "field source")),
                        new MemberPath(targetOwner.owner,
                            requireSrg(columns[1], lineNumber, "field target"))));
                } else if (columns.length == 3 && columns[1].startsWith("(")) {
                    String sourceDescriptor = requireSrg(
                        columns[1], lineNumber, "method source descriptor");
                    members.add(SrgMember.method(
                        new MemberPath(sourceOwner.owner,
                            requireSrg(columns[0], lineNumber, "method source")),
                        sourceDescriptor,
                        new MemberPath(targetOwner.owner,
                            requireSrg(columns[2], lineNumber, "method target")),
                        null));
                } else {
                    throw bad(lineNumber, "invalid TSRG member entry");
                }
            }
        }

        Map<String, String> inverseClasses = invert(classes, "class");
        Map<MemberKey, String> forwardFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> forwardMethods = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseMethods = new LinkedHashMap<MemberKey, String>();
        for (SrgMember member : members) {
            String targetDescriptor = member.method
                ? mapDescriptor(member.sourceDescriptor, classes) : "";
            MemberKey source = new MemberKey(
                member.source.owner, member.source.name, member.sourceDescriptor);
            MemberKey target = new MemberKey(
                member.target.owner, member.target.name, targetDescriptor);
            if (member.method) {
                putUnique(forwardMethods, source, member.target.name, "method");
                putInverseOrAmbiguous(inverseMethods, target, member.source.name);
            } else {
                putUnique(forwardFields, source, member.target.name, "field");
                putInverseOrAmbiguous(inverseFields, target, member.source.name);
            }
        }
        return new NameMappings(
            classes, inverseClasses, forwardFields, inverseFields, forwardMethods, inverseMethods);
    }

    /** Parses TSRG2 and optionally replaces its target class namespace with an official class map. */
    static NameMappings parseTsrg2(String text, Map<String, String> targetClassOverrides) {
        Map<String, String> classes = new LinkedHashMap<String, String>();
        List<SrgMember> members = new ArrayList<SrgMember>();
        String sourceOwner = null;
        String targetOwner = null;
        boolean header = false;
        String[] lines = text.split("\\r?\\n");
        for (int lineNumber = 0; lineNumber < lines.length; lineNumber++) {
            String raw = lines[lineNumber];
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] columns = line.split("\\s+");
            if (!header) {
                if (columns.length < 3 || !"tsrg2".equals(columns[0])
                    || !"obf".equals(columns[1]) || !"srg".equals(columns[2])) {
                    throw bad(lineNumber, "expected TSRG2 obf-to-srg header");
                }
                header = true;
                continue;
            }
            if (!Character.isWhitespace(raw.charAt(0))) {
                if (columns.length < 2) throw bad(lineNumber, "invalid TSRG2 class entry");
                sourceOwner = requireSrg(columns[0], lineNumber, "class source");
                targetOwner = targetClassOverrides == null
                    ? requireSrg(columns[1], lineNumber, "class target")
                    : targetClassOverrides.get(sourceOwner);
                if (targetOwner != null) putUnique(classes, sourceOwner, targetOwner, "class");
                continue;
            }
            if (raw.startsWith("\t\t")) continue;
            if (sourceOwner == null) throw bad(lineNumber, "TSRG2 member before class mapping");
            if (targetOwner == null) continue;
            if (columns.length >= 3 && !columns[1].startsWith("(")) {
                members.add(SrgMember.field(
                    new MemberPath(sourceOwner,
                        requireSrg(columns[0], lineNumber, "field source")),
                    new MemberPath(targetOwner,
                        requireSrg(columns[1], lineNumber, "field target"))));
            } else if (columns.length >= 4 && columns[1].startsWith("(")) {
                String sourceDescriptor = requireSrg(
                    columns[1], lineNumber, "method source descriptor");
                members.add(SrgMember.method(
                    new MemberPath(sourceOwner,
                        requireSrg(columns[0], lineNumber, "method source")),
                    sourceDescriptor,
                    new MemberPath(targetOwner,
                        requireSrg(columns[2], lineNumber, "method target")),
                    null));
            } else {
                throw bad(lineNumber, "invalid TSRG2 member entry");
            }
        }
        if (!header) throw bad(0, "empty TSRG2 mapping");

        Map<String, String> inverseClasses = invert(classes, "class");
        Map<MemberKey, String> forwardFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> forwardMethods = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseMethods = new LinkedHashMap<MemberKey, String>();
        for (SrgMember member : members) {
            String targetDescriptor = member.method
                ? mapDescriptor(member.sourceDescriptor, classes) : "";
            MemberKey source = new MemberKey(
                member.source.owner, member.source.name, member.sourceDescriptor);
            MemberKey target = new MemberKey(
                member.target.owner, member.target.name, targetDescriptor);
            if (member.method) {
                putUnique(forwardMethods, source, member.target.name, "method");
                putUnique(inverseMethods, target, member.source.name, "method");
            } else {
                putUnique(forwardFields, source, member.target.name, "field");
                putUnique(inverseFields, target, member.source.name, "field");
            }
        }
        return new NameMappings(
            classes, inverseClasses, forwardFields, inverseFields, forwardMethods, inverseMethods);
    }

    /** Builds a target-namespace-to-friendly overlay from globally named MCP CSV entries. */
    NameMappings targetRenameOverlay(
        Map<String, String> methodNames,
        Map<String, String> fieldNames) {
        Map<MemberKey, String> forwardFields = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseFields = new LinkedHashMap<MemberKey, String>();
        for (MemberKey runtime : obfuscatedToNamedFields.keySet()) {
            String friendly = fieldNames.get(runtime.name);
            if (friendly == null || friendly.equals(runtime.name)) continue;
            putUnique(forwardFields, runtime, friendly, "field");
            putUnique(inverseFields,
                new MemberKey(runtime.owner, friendly, runtime.descriptor), runtime.name, "field");
        }
        Map<MemberKey, String> forwardMethods = new LinkedHashMap<MemberKey, String>();
        Map<MemberKey, String> inverseMethods = new LinkedHashMap<MemberKey, String>();
        for (MemberKey runtime : obfuscatedToNamedMethods.keySet()) {
            String friendly = methodNames.get(runtime.name);
            if (friendly == null || friendly.equals(runtime.name)) continue;
            putUnique(forwardMethods, runtime, friendly, "method");
            putUnique(inverseMethods,
                new MemberKey(runtime.owner, friendly, runtime.descriptor), runtime.name, "method");
        }
        return new NameMappings(
            new LinkedHashMap<String, String>(),
            new LinkedHashMap<String, String>(),
            forwardFields,
            inverseFields,
            forwardMethods,
            inverseMethods);
    }

    NameMappings inverted() {
        return new NameMappings(
            obfuscatedToNamedClasses,
            namedToObfuscatedClasses,
            obfuscatedToNamedFields,
            namedToObfuscatedFields,
            obfuscatedToNamedMethods,
            namedToObfuscatedMethods);
    }

    View namedToObfuscated(ClassHierarchy namedHierarchy) {
        return new View(
            namedToObfuscatedClasses,
            namedToObfuscatedFields,
            namedToObfuscatedMethods,
            namedHierarchy);
    }

    View obfuscatedToNamed(ClassHierarchy obfuscatedHierarchy) {
        return new View(
            obfuscatedToNamedClasses,
            obfuscatedToNamedFields,
            obfuscatedToNamedMethods,
            obfuscatedHierarchy);
    }

    /** True when remapping through this view cannot change any name. */
    boolean isIdentity() {
        return namedToObfuscatedClasses.isEmpty()
            && namedToObfuscatedFields.isEmpty()
            && namedToObfuscatedMethods.isEmpty();
    }

    int classCount() {
        return namedToObfuscatedClasses.size();
    }

    int fieldCount() {
        return namedToObfuscatedFields.size();
    }

    int methodCount() {
        return namedToObfuscatedMethods.size();
    }

    Map<String, String> invertedClassNames() {
        return new LinkedHashMap<String, String>(obfuscatedToNamedClasses);
    }

    private static String stripLineRange(String line) {
        int first = line.indexOf(':');
        if (first <= 0 || !digits(line, 0, first)) return line;
        int second = line.indexOf(':', first + 1);
        if (second <= first + 1 || !digits(line, first + 1, second)) return line;
        return line.substring(second + 1);
    }

    private static String stripTrailingLineRange(String line) {
        int close = line.lastIndexOf(')');
        if (close < 0 || close == line.length() - 1) return line;
        String suffix = line.substring(close + 1);
        if (!suffix.matches(":\\d+:\\d+")) return line;
        return line.substring(0, close + 1);
    }

    private static boolean digits(String value, int start, int end) {
        for (int i = start; i < end; i++) if (!Character.isDigit(value.charAt(i))) return false;
        return start < end;
    }

    private static String internal(String binaryName) {
        return binaryName.replace('.', '/');
    }

    private static String mapClass(Map<String, String> classes, String internalName) {
        String mapped = classes.get(internalName);
        return mapped == null ? internalName : mapped;
    }

    private static String mapDescriptor(final String descriptor, final Map<String, String> classes) {
        Remapper remapper = new Remapper(Opcodes.ASM9) {
            @Override
            public String map(String internalName) {
                return mapClass(classes, internalName);
            }
        };
        return descriptor.startsWith("(")
            ? remapper.mapMethodDesc(descriptor) : remapper.mapDesc(descriptor);
    }

    private static String requireTiny(String value, int lineNumber, String label) {
        if (value.isEmpty()) throw bad(lineNumber, "empty " + label);
        return value;
    }

    private static String requireSrg(String value, int lineNumber, String label) {
        if (value == null || value.isEmpty()) throw bad(lineNumber, "empty " + label);
        return value;
    }

    private static MemberPath memberPath(String value, int lineNumber, String label) {
        requireSrg(value, lineNumber, label);
        int slash = value.lastIndexOf('/');
        if (slash <= 0 || slash == value.length() - 1) {
            throw bad(lineNumber, "invalid " + label);
        }
        return new MemberPath(value.substring(0, slash), value.substring(slash + 1));
    }

    private static int namespaceIndex(String[] header, String namespace) {
        for (int column = 3; column < header.length; column++) {
            if (namespace.equals(header[column])) return column - 3;
        }
        throw new IllegalArgumentException(
            "Tiny v2 namespace is absent: " + namespace + "; available="
                + java.util.Arrays.asList(header).subList(3, header.length));
    }

    private static String tinyName(String[] columns, int namesOffset, int namespaceIndex) {
        String base = columns[namesOffset];
        String selected = columns[namesOffset + namespaceIndex];
        return selected.isEmpty() ? base : selected;
    }

    private static <K> void putUnique(Map<K, String> map, K key, String value, String kind) {
        String previous = map.put(key, value);
        if (previous != null && !previous.equals(value)) {
            throw new IllegalArgumentException(kind + " mapping collision for " + key);
        }
    }

    /**
     * Records a best-effort inverse for mapping formats whose forward relation is valid but not
     * bijective. Forge's first-generation TSRG files contain real examples of this. A remap in the
     * ambiguous direction deliberately preserves the submitted name instead of choosing one of the
     * source names nondeterministically.
     */
    private static <K> void putInverseOrAmbiguous(Map<K, String> map, K key, String value) {
        String previous = map.get(key);
        if (previous == null) {
            map.put(key, value);
        } else if (!previous.equals(value)) {
            map.put(key, AMBIGUOUS);
        }
    }

    private static Map<String, String> invert(Map<String, String> source, String kind) {
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            putUnique(result, entry.getValue(), entry.getKey(), kind);
        }
        return result;
    }

    private static IllegalArgumentException bad(int zeroBasedLine, String message) {
        return new IllegalArgumentException(message + " at mapping line " + (zeroBasedLine + 1));
    }

    static final class View extends Remapper {
        private final Map<String, String> classes;
        private final Map<MemberKey, String> fields;
        private final Map<MemberKey, String> methods;
        private final Map<OwnerName, String> uniqueFields;
        private final Map<OwnerName, String> uniqueMethods;
        private final ClassHierarchy hierarchy;

        View(
            Map<String, String> classes,
            Map<MemberKey, String> fields,
            Map<MemberKey, String> methods,
            ClassHierarchy hierarchy) {
            super(Opcodes.ASM9);
            this.classes = classes;
            this.fields = fields;
            this.methods = methods;
            this.uniqueFields = unique(fields);
            this.uniqueMethods = unique(methods);
            this.hierarchy = hierarchy;
        }

        @Override
        public String map(String internalName) {
            String mapped = classes.get(internalName);
            return mapped == null ? internalName : mapped;
        }

        @Override
        public String mapFieldName(String owner, String name, String descriptor) {
            String mapped = inherited(fields, owner, name, descriptor);
            if (AMBIGUOUS.equals(mapped)) return name;
            if (mapped == null) mapped = inheritedUnique(uniqueFields, owner, name);
            return mapped == null ? name : mapped;
        }

        @Override
        public String mapMethodName(String owner, String name, String descriptor) {
            if ("<init>".equals(name) || "<clinit>".equals(name)) return name;
            String mapped = inherited(methods, owner, name, descriptor);
            return mapped == null || AMBIGUOUS.equals(mapped) ? name : mapped;
        }

        @Override
        public String mapInvokeDynamicMethodName(
            String name,
            String descriptor,
            Handle bootstrapMethodHandle,
            Object... bootstrapMethodArguments) {
            if (bootstrapMethodHandle != null
                && "java/lang/invoke/LambdaMetafactory".equals(bootstrapMethodHandle.getOwner())
                && bootstrapMethodArguments.length > 0
                && bootstrapMethodArguments[0] instanceof Type) {
                Type sam = (Type) bootstrapMethodArguments[0];
                Type result = Type.getReturnType(descriptor);
                if (sam.getSort() == Type.METHOD && result.getSort() == Type.OBJECT) {
                    return mapMethodName(result.getInternalName(), name, sam.getDescriptor());
                }
            }
            return super.mapInvokeDynamicMethodName(
                name, descriptor, bootstrapMethodHandle, bootstrapMethodArguments);
        }

        @Override
        public String mapAnnotationAttributeName(String descriptor, String name) {
            Type annotation = Type.getType(descriptor);
            if (annotation.getSort() != Type.OBJECT) return name;
            String mapped = inheritedUnique(uniqueMethods, annotation.getInternalName(), name);
            return mapped == null ? name : mapped;
        }

        @Override
        public String mapRecordComponentName(String owner, String name, String descriptor) {
            String mapped = inherited(fields, owner, name, descriptor);
            if (AMBIGUOUS.equals(mapped)) return name;
            if (mapped == null) mapped = inheritedUnique(uniqueMethods, owner, name);
            return mapped == null ? name : mapped;
        }

        byte[] remap(byte[] classBytes) {
            ClassReader reader = new ClassReader(classBytes);
            ClassWriter writer = new ClassWriter(reader, 0);
            reader.accept(classRemapper(writer), 0);
            return writer.toByteArray();
        }

        private ClassVisitor classRemapper(ClassVisitor visitor) {
            return new ClassRemapper(visitor, this) {
                @Override
                protected AnnotationVisitor createAnnotationRemapper(
                    String descriptor,
                    AnnotationVisitor annotationVisitor) {
                    return View.this.annotationRemapper(descriptor, annotationVisitor);
                }

                @Override
                protected FieldVisitor createFieldRemapper(FieldVisitor fieldVisitor) {
                    return new FieldRemapper(fieldVisitor, View.this) {
                        @Override
                        protected AnnotationVisitor createAnnotationRemapper(
                            String descriptor,
                            AnnotationVisitor annotationVisitor) {
                            return View.this.annotationRemapper(descriptor, annotationVisitor);
                        }
                    };
                }

                @Override
                protected MethodVisitor createMethodRemapper(MethodVisitor methodVisitor) {
                    return new MethodRemapper(methodVisitor, View.this) {
                        @Override
                        protected AnnotationVisitor createAnnotationRemapper(
                            String descriptor,
                            AnnotationVisitor annotationVisitor) {
                            return View.this.annotationRemapper(descriptor, annotationVisitor);
                        }

                        @Override
                        protected AnnotationVisitor createAnnotationRemapper(
                            AnnotationVisitor annotationVisitor) {
                            return View.this.annotationRemapper(null, annotationVisitor);
                        }
                    };
                }

                @Override
                protected RecordComponentVisitor createRecordComponentRemapper(
                    RecordComponentVisitor recordComponentVisitor) {
                    return new RecordComponentRemapper(recordComponentVisitor, View.this) {
                        @Override
                        protected AnnotationVisitor createAnnotationRemapper(
                            String descriptor,
                            AnnotationVisitor annotationVisitor) {
                            return View.this.annotationRemapper(descriptor, annotationVisitor);
                        }
                    };
                }
            };
        }

        private AnnotationVisitor annotationRemapper(
            final String annotationDescriptor,
            AnnotationVisitor visitor) {
            return new AnnotationRemapper(annotationDescriptor, visitor, this) {
                @Override
                public void visitEnum(String name, String descriptor, String value) {
                    Type enumType = Type.getType(descriptor);
                    String mapped = value;
                    if (enumType.getSort() == Type.OBJECT) {
                        mapped = View.this.mapFieldName(enumType.getInternalName(), value, descriptor);
                    }
                    super.visitEnum(name, descriptor, mapped);
                }

                @Override
                protected AnnotationVisitor createAnnotationRemapper(
                    String descriptor,
                    AnnotationVisitor annotationVisitor) {
                    return View.this.annotationRemapper(descriptor, annotationVisitor);
                }

                @Override
                protected AnnotationVisitor createAnnotationRemapper(
                    AnnotationVisitor annotationVisitor) {
                    return View.this.annotationRemapper(null, annotationVisitor);
                }
            };
        }

        private String inherited(
            Map<MemberKey, String> mappings,
            String owner,
            String name,
            String descriptor) {
            List<List<String>> levels = hierarchy == null
                ? java.util.Collections.singletonList(java.util.Collections.singletonList(owner))
                : hierarchy.searchLevels(owner);
            for (List<String> level : levels) {
                String result = null;
                for (String candidate : level) {
                    String mapped = mappings.get(new MemberKey(candidate, name, descriptor));
                    if (mapped == null) continue;
                    if (AMBIGUOUS.equals(mapped)) return AMBIGUOUS;
                    if (result != null && !result.equals(mapped)) {
                        // A class can implement unrelated interfaces that assign different target
                        // names to the same source signature. No single inherited rename is valid
                        // for the implementing declaration, so preserve its submitted name.
                        return AMBIGUOUS;
                    }
                    result = mapped;
                }
                if (result != null) return result;
            }
            return null;
        }

        private String inheritedUnique(Map<OwnerName, String> mappings, String owner, String name) {
            List<List<String>> levels = hierarchy == null
                ? java.util.Collections.singletonList(java.util.Collections.singletonList(owner))
                : hierarchy.searchLevels(owner);
            for (List<String> level : levels) {
                String result = null;
                for (String candidate : level) {
                    String mapped = mappings.get(new OwnerName(candidate, name));
                    if (mapped == null || AMBIGUOUS.equals(mapped)) continue;
                    if (result != null && !result.equals(mapped)) {
                        throw new IllegalArgumentException(
                            "ambiguous inherited member name mapping for " + owner + '.' + name);
                    }
                    result = mapped;
                }
                if (result != null) return result;
            }
            return null;
        }

        private static Map<OwnerName, String> unique(Map<MemberKey, String> mappings) {
            Map<OwnerName, String> result = new HashMap<OwnerName, String>();
            for (Map.Entry<MemberKey, String> entry : mappings.entrySet()) {
                OwnerName key = new OwnerName(entry.getKey().owner, entry.getKey().name);
                String previous = result.get(key);
                if (previous == null) result.put(key, entry.getValue());
                else if (!previous.equals(entry.getValue())) result.put(key, AMBIGUOUS);
            }
            return result;
        }
    }

    private static final class RawMember {
        final boolean method;
        final String owner;
        final String namedName;
        final String obfuscatedName;
        final String type;
        final String arguments;

        private RawMember(
            boolean method,
            String owner,
            String namedName,
            String obfuscatedName,
            String type,
            String arguments) {
            this.method = method;
            this.owner = owner;
            this.namedName = namedName;
            this.obfuscatedName = obfuscatedName;
            this.type = type;
            this.arguments = arguments;
        }

        static RawMember field(String owner, String named, String obfuscated, String type) {
            return new RawMember(false, owner, named, obfuscated, type, null);
        }

        static RawMember method(
            String owner,
            String named,
            String obfuscated,
            String returnType,
            String arguments) {
            return new RawMember(true, owner, named, obfuscated, returnType, arguments);
        }

        String descriptor(Map<String, String> classMappings, boolean obfuscated) {
            if (!method) return typeDescriptor(type, classMappings, obfuscated);
            StringBuilder result = new StringBuilder("(");
            if (!arguments.isEmpty()) {
                for (String argument : arguments.split(",")) {
                    result.append(typeDescriptor(argument.trim(), classMappings, obfuscated));
                }
            }
            return result.append(')')
                .append(typeDescriptor(type, classMappings, obfuscated)).toString();
        }

        private static String typeDescriptor(
            String supplied,
            Map<String, String> classMappings,
            boolean obfuscated) {
            String type = supplied.trim();
            int dimensions = 0;
            while (type.endsWith("[]")) {
                dimensions++;
                type = type.substring(0, type.length() - 2);
            }
            String descriptor;
            if ("void".equals(type)) descriptor = "V";
            else if ("boolean".equals(type)) descriptor = "Z";
            else if ("byte".equals(type)) descriptor = "B";
            else if ("char".equals(type)) descriptor = "C";
            else if ("short".equals(type)) descriptor = "S";
            else if ("int".equals(type)) descriptor = "I";
            else if ("long".equals(type)) descriptor = "J";
            else if ("float".equals(type)) descriptor = "F";
            else if ("double".equals(type)) descriptor = "D";
            else {
                String internal = type.replace('.', '/');
                if (obfuscated) internal = mapClass(classMappings, internal);
                descriptor = 'L' + internal + ';';
            }
            StringBuilder result = new StringBuilder();
            for (int i = 0; i < dimensions; i++) result.append('[');
            return result.append(descriptor).toString();
        }
    }

    private static final class TinyMember {
        final boolean method;
        final String owner;
        final String descriptor;
        final String sourceName;
        final String targetName;

        TinyMember(
            boolean method,
            String owner,
            String descriptor,
            String sourceName,
            String targetName) {
            this.method = method;
            this.owner = owner;
            this.descriptor = descriptor;
            this.sourceName = sourceName;
            this.targetName = targetName;
        }
    }

    private static final class MemberPath {
        final String owner;
        final String name;

        MemberPath(String owner, String name) {
            this.owner = owner;
            this.name = name;
        }
    }

    private static final class SrgMember {
        final boolean method;
        final MemberPath source;
        final String sourceDescriptor;
        final MemberPath target;
        final String targetDescriptor;

        private SrgMember(
            boolean method,
            MemberPath source,
            String sourceDescriptor,
            MemberPath target,
            String targetDescriptor) {
            this.method = method;
            this.source = source;
            this.sourceDescriptor = sourceDescriptor;
            this.target = target;
            this.targetDescriptor = targetDescriptor;
        }

        static SrgMember field(MemberPath source, MemberPath target) {
            return new SrgMember(false, source, "", target, "");
        }

        static SrgMember method(
            MemberPath source,
            String sourceDescriptor,
            MemberPath target,
            String targetDescriptor) {
            return new SrgMember(true, source, sourceDescriptor, target, targetDescriptor);
        }
    }

    private static final class MemberKey {
        final String owner;
        final String name;
        final String descriptor;

        MemberKey(String owner, String name, String descriptor) {
            this.owner = owner;
            this.name = name;
            this.descriptor = descriptor;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof MemberKey)) return false;
            MemberKey key = (MemberKey) other;
            return owner.equals(key.owner) && name.equals(key.name) && descriptor.equals(key.descriptor);
        }

        @Override
        public int hashCode() {
            return (owner.hashCode() * 31 + name.hashCode()) * 31 + descriptor.hashCode();
        }

        @Override
        public String toString() {
            return owner + '.' + name + descriptor;
        }
    }

    private static final class OwnerName {
        final String owner;
        final String name;

        OwnerName(String owner, String name) {
            this.owner = owner;
            this.name = name;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof OwnerName)) return false;
            OwnerName key = (OwnerName) other;
            return owner.equals(key.owner) && name.equals(key.name);
        }

        @Override
        public int hashCode() {
            return owner.hashCode() * 31 + name.hashCode();
        }
    }
}
