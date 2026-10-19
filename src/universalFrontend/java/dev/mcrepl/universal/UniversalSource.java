package dev.mcrepl.universal;

import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ModifiersTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeParameterTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/** JDK-only parser and source specializer for universal REPL compilation units. */
final class UniversalSource {
    private static final String API = "dev.mcrepl.api.";
    private static final Set<String> API_ANNOTATIONS = Collections.unmodifiableSet(
        new LinkedHashSet<String>(Arrays.asList("ReplTarget", "SourceMapping", "SourceMappings", "Ver")));
    private static final Set<String> LOADER_SELECTORS = Collections.unmodifiableSet(
        new LinkedHashSet<String>(Arrays.asList("*", "vanilla", "fabric", "legacy-fabric", "forge", "neoforge")));
    private static final Set<String> SIDE_SELECTORS = Collections.unmodifiableSet(
        new LinkedHashSet<String>(Arrays.asList("*", "client", "server")));
    private static final Pattern VERSION = Pattern.compile("[0-9]+(?:\\.[0-9]+)*");

    private final String fileName;
    private final String source;
    private final CompilationUnitTree unit;
    private final SourcePositions positions;
    private final Map<String, String> annotationImports;
    private final Map<String, String> typeImports;
    private final List<Edit> importEdits;
    private final ClassTree targetClass;
    private final Descriptor descriptor;

    private UniversalSource(
        String fileName,
        String source,
        CompilationUnitTree unit,
        SourcePositions positions,
        Map<String, String> annotationImports,
        Map<String, String> typeImports,
        List<Edit> importEdits,
        ClassTree targetClass,
        Descriptor descriptor) {
        this.fileName = fileName;
        this.source = source;
        this.unit = unit;
        this.positions = positions;
        this.annotationImports = annotationImports;
        this.typeImports = typeImports;
        this.importEdits = importEdits;
        this.targetClass = targetClass;
        this.descriptor = descriptor;
    }

    static UniversalSource parse(String fileName, String source) throws IOException {
        return parse(fileName, source, true);
    }

    static UniversalSource parseSidecar(String fileName, String source) throws IOException {
        return parse(fileName, source, false);
    }

    private static UniversalSource parse(String fileName, String source, boolean entry) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("universal source parsing requires a JDK compiler");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
        JavaFileObject input = new StringSource(fileName, source);
        JavacTask task = (JavacTask) compiler.getTask(
            null, null, diagnostics, Arrays.asList("-proc:none", "-Xlint:none"), null,
            Collections.singletonList(input));
        CompilationUnitTree unit = null;
        for (CompilationUnitTree candidate : task.parse()) {
            if (unit != null) throw new IllegalArgumentException("universal source contains multiple units");
            unit = candidate;
        }
        String syntaxErrors = syntaxErrors(diagnostics);
        if (!syntaxErrors.isEmpty()) throw new IOException("cannot parse universal source:\n" + syntaxErrors);
        if (unit == null) throw new IOException("javac parsed no compilation unit from " + fileName);
        SourcePositions positions = Trees.instance(task).getSourcePositions();

        Map<String, String> annotationImports = new LinkedHashMap<String, String>();
        Map<String, String> typeImports = new LinkedHashMap<String, String>();
        List<Edit> importEdits = new ArrayList<Edit>();
        for (ImportTree imported : unit.getImports()) {
            String qualified = imported.getQualifiedIdentifier().toString();
            if (imported.isStatic()) {
                throw error(fileName, unit, positions, imported,
                    "static imports are not supported in universal source; qualify the member explicitly");
            }
            if (qualified.endsWith(".*")) {
                throw error(fileName, unit, positions, imported,
                    "wildcard imports are not supported in universal source; import types explicitly");
            }
            int dot = qualified.lastIndexOf('.');
            if (dot <= 0 || dot == qualified.length() - 1) {
                throw error(fileName, unit, positions, imported, "invalid explicit import " + qualified);
            }
            String simple = qualified.substring(dot + 1);
            Map<String, String> destination = qualified.startsWith(API) && API_ANNOTATIONS.contains(simple)
                ? annotationImports : typeImports;
            String previous = destination.put(simple, qualified);
            if (previous != null && !previous.equals(qualified)) {
                throw error(fileName, unit, positions, imported,
                    "imported simple name " + simple + " collides between " + previous + " and " + qualified);
            }
            importEdits.add(Edit.delete(start(unit, positions, imported), end(unit, positions, imported), "import"));
        }

        ClassTree targetClass = null;
        AnnotationTree targetAnnotation = null;
        for (Tree declaration : unit.getTypeDecls()) {
            if (!(declaration instanceof ClassTree)) continue;
            ClassTree type = (ClassTree) declaration;
            AnnotationTree candidate = annotation(type.getModifiers(), "ReplTarget", annotationImports);
            if (candidate == null) continue;
            if (targetClass != null) {
                throw error(fileName, unit, positions, candidate,
                    "a universal source must declare exactly one @ReplTarget top-level type");
            }
            targetClass = type;
            targetAnnotation = candidate;
        }
        if (entry && targetClass == null) {
            throw new IllegalArgumentException(fileName
                + ": no @ReplTarget top-level type; import dev.mcrepl.api.ReplTarget explicitly");
        }
        if (!entry && targetClass != null) {
            throw new IllegalArgumentException(fileName
                + ": @ReplTarget belongs only on the REPL entry file");
        }

        Descriptor descriptor = null;
        if (entry) {
            Map<String, ExpressionTree> targetValues = arguments(targetAnnotation, "versions");
            requireOnly(targetValues, "@ReplTarget", "versions", "loaders", "sides", "defaultMapping");
            String declaredVersions = requiredString(targetValues, "versions", "@ReplTarget versions");
            VersionRange targetRange = VersionRange.parse(declaredVersions, true, "@ReplTarget versions");
            Selector targetSelector = new Selector(
                targetRange,
                strings(targetValues.get("loaders"), Collections.singleton("*"),
                    LOADER_SELECTORS, "@ReplTarget loaders"),
                strings(targetValues.get("sides"), new LinkedHashSet<String>(Arrays.asList("client", "server")),
                    SIDE_SELECTORS, "@ReplTarget sides"));
            String defaultMapping = optionalString(targetValues, "defaultMapping", "");
            defaultMapping = normalizeMapping(defaultMapping, "@ReplTarget defaultMapping");

            List<MappingRule> mappings = new ArrayList<MappingRule>();
            for (AnnotationTree candidate : sourceMappings(
                targetClass.getModifiers(), annotationImports)) {
                Map<String, ExpressionTree> values = arguments(candidate, "value");
                requireOnly(values, "@SourceMapping", "value", "versions", "loaders", "sides");
                String mapping = normalizeMapping(requiredString(values, "value", "@SourceMapping value"),
                    "@SourceMapping value");
                VersionRange range = VersionRange.parse(
                    optionalString(values, "versions", "[,]"), false, "@SourceMapping versions");
                mappings.add(new MappingRule(new Selector(
                    range,
                    strings(values.get("loaders"), Collections.singleton("*"),
                        LOADER_SELECTORS, "@SourceMapping loaders"),
                    strings(values.get("sides"), new LinkedHashSet<String>(Arrays.asList("client", "server")),
                        SIDE_SELECTORS, "@SourceMapping sides")), mapping, location(unit, positions, candidate)));
            }
            descriptor = new Descriptor(targetSelector, defaultMapping, mappings);
        } else {
            rejectSidecarOwnership(fileName, unit, positions, annotationImports);
        }
        UniversalSource parsed = new UniversalSource(fileName, source, unit, positions,
            annotationImports, typeImports, importEdits, targetClass, descriptor);
        parsed.rejectImportShadowing();
        return parsed;
    }

    /** Repeated {@code @SourceMapping}s plus those written inside an explicit {@code @SourceMappings}. */
    private static List<AnnotationTree> sourceMappings(
        ModifiersTree modifiers,
        Map<String, String> imports) {
        List<AnnotationTree> result = new ArrayList<AnnotationTree>();
        for (AnnotationTree candidate : modifiers.getAnnotations()) {
            if (recognized(candidate, "SourceMapping", imports)) {
                result.add(candidate);
            } else if (recognized(candidate, "SourceMappings", imports)) {
                Map<String, ExpressionTree> values = arguments(candidate, "value");
                requireOnly(values, "@SourceMappings", "value");
                ExpressionTree value = values.get("value");
                List<? extends ExpressionTree> contained = value instanceof NewArrayTree
                    ? ((NewArrayTree) value).getInitializers()
                    : Collections.singletonList(value);
                if (contained == null) throw new IllegalArgumentException("@SourceMappings value is invalid");
                for (ExpressionTree item : contained) {
                    if (!(item instanceof AnnotationTree)
                        || !recognized((AnnotationTree) item, "SourceMapping", imports)) {
                        throw new IllegalArgumentException(
                            "@SourceMappings may contain only @SourceMapping annotations");
                    }
                    result.add((AnnotationTree) item);
                }
            }
        }
        return result;
    }

    Descriptor descriptor() {
        return descriptor;
    }

    Specialized specialize(Target target) {
        if (descriptor != null && !descriptor.targets.matches(target)) {
            throw new IllegalArgumentException(fileName + ": target " + target
                + " is outside @ReplTarget " + descriptor.targets);
        }
        String sourceMapping = descriptor == null ? null : descriptor.mappingFor(target, fileName);
        final List<Edit> edits = new ArrayList<Edit>(importEdits);
        if (targetClass != null) {
            removeAnnotation(edits, annotation(targetClass.getModifiers(), "ReplTarget", annotationImports));
            for (AnnotationTree candidate : targetClass.getModifiers().getAnnotations()) {
                if (recognized(candidate, "SourceMapping", annotationImports)
                    || recognized(candidate, "SourceMappings", annotationImports)) {
                    removeAnnotation(edits, candidate);
                }
            }
        }

        for (Tree declaration : unit.getTypeDecls()) {
            if (!(declaration instanceof ClassTree)) continue;
            if (declaration == targetClass) {
                collectMembers((ClassTree) declaration, target, edits);
            } else {
                collectDeclaration(declaration, target, edits);
            }
        }
        qualifyImports(edits);
        return new Specialized(apply(source, edits), sourceMapping, target);
    }

    private static void rejectSidecarOwnership(
        String fileName,
        CompilationUnitTree unit,
        SourcePositions positions,
        Map<String, String> annotationImports) {
        for (Tree declaration : unit.getTypeDecls()) {
            if (!(declaration instanceof ClassTree)) continue;
            ClassTree type = (ClassTree) declaration;
            for (AnnotationTree candidate : type.getModifiers().getAnnotations()) {
                if (recognized(candidate, "ReplTarget", annotationImports)
                    || recognized(candidate, "SourceMapping", annotationImports)
                    || recognized(candidate, "SourceMappings", annotationImports)) {
                    throw error(fileName, unit, positions, candidate,
                        "@ReplTarget and @SourceMapping belong only on the REPL entry file");
                }
            }
        }
    }

    private void collectMembers(ClassTree owner, Target target, List<Edit> edits) {
        for (Tree member : owner.getMembers()) collectDeclaration(member, target, edits);
    }

    private void collectDeclaration(Tree declaration, Target target, List<Edit> edits) {
        ModifiersTree modifiers = modifiers(declaration);
        if (modifiers == null) return;
        AnnotationTree version = annotation(modifiers, "Ver", annotationImports);
        if (version != null) {
            Selector selector = selector(arguments(version, "versions"), "@Ver", false);
            if (!selector.matches(target)) {
                edits.add(Edit.delete(start(unit, positions, declaration), end(unit, positions, declaration),
                    "non-matching @Ver declaration"));
                return;
            }
            removeAnnotation(edits, version);
            String declaredName = declarationName(declaration);
            if (declaredName != null) {
                int suffix = declaredName.lastIndexOf('$');
                if (suffix > 0 && suffix < declaredName.length() - 1) {
                    String logicalName = declaredName.substring(0, suffix);
                    int[] nameRange = declarationNameRange(declaration, declaredName);
                    edits.add(Edit.replace(nameRange[0], nameRange[1], logicalName, "variant declaration name"));
                }
            }
        }
        if (declaration instanceof ClassTree) collectMembers((ClassTree) declaration, target, edits);
    }

    private Selector selector(Map<String, ExpressionTree> values, String label, boolean closed) {
        requireOnly(values, label, "value", "versions", "loaders", "sides");
        String versions = optionalString(values, "versions", "");
        String value = optionalString(values, "value", "");
        if (!versions.isEmpty() && !value.isEmpty()) {
            throw new IllegalArgumentException(fileName + ": " + label
                + " cannot specify both value and versions");
        }
        String range = !versions.isEmpty() ? versions : !value.isEmpty() ? value : "[,]";
        return new Selector(
            VersionRange.parse(range, closed, label + " versions"),
            strings(values.get("loaders"), Collections.singleton("*"),
                LOADER_SELECTORS, label + " loaders"),
            strings(values.get("sides"), new LinkedHashSet<String>(Arrays.asList("client", "server")),
                SIDE_SELECTORS, label + " sides"));
    }

    private void qualifyImports(final List<Edit> edits) {
        if (typeImports.isEmpty()) return;
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitImport(ImportTree tree, Void unused) {
                return null;
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree tree, Void unused) {
                for (Tree argument : tree.getTypeArguments()) scan(argument, unused);
                ExpressionTree select = tree.getMethodSelect();
                if (select instanceof MemberSelectTree) {
                    scan(((MemberSelectTree) select).getExpression(), unused);
                } else if (!(select instanceof IdentifierTree)) {
                    scan(select, unused);
                }
                for (ExpressionTree argument : tree.getArguments()) scan(argument, unused);
                return null;
            }

            @Override
            public Void visitMemberReference(MemberReferenceTree tree, Void unused) {
                scan(tree.getQualifierExpression(), unused);
                List<? extends ExpressionTree> typeArguments = tree.getTypeArguments();
                if (typeArguments != null) {
                    for (ExpressionTree argument : typeArguments) scan(argument, unused);
                }
                return null;
            }

            @Override
            public Void visitIdentifier(IdentifierTree tree, Void unused) {
                String qualified = typeImports.get(tree.getName().toString());
                if (qualified != null) {
                    edits.add(Edit.replace(start(unit, positions, tree), end(unit, positions, tree),
                        qualified, "qualified import"));
                }
                return null;
            }
        }.scan(unit, null);
    }

    private void rejectImportShadowing() {
        if (typeImports.isEmpty()) return;
        new TreeScanner<Void, Void>() {
            @Override
            public Void visitVariable(VariableTree tree, Void unused) {
                reject(tree.getName().toString(), tree, "variable");
                return super.visitVariable(tree, unused);
            }

            @Override
            public Void visitTypeParameter(TypeParameterTree tree, Void unused) {
                reject(tree.getName().toString(), tree, "type parameter");
                return super.visitTypeParameter(tree, unused);
            }

            @Override
            public Void visitClass(ClassTree tree, Void unused) {
                reject(tree.getSimpleName().toString(), tree, "declared type");
                return super.visitClass(tree, unused);
            }

            private void reject(String name, Tree tree, String kind) {
                String imported = typeImports.get(name);
                if (imported != null) {
                    throw error(fileName, unit, positions, tree, kind + " " + name
                        + " shadows imported type " + imported
                        + "; use its fully qualified name in universal source");
                }
            }
        }.scan(unit, null);
    }

    private void removeAnnotation(List<Edit> edits, AnnotationTree annotation) {
        if (annotation != null) edits.add(Edit.delete(
            start(unit, positions, annotation), end(unit, positions, annotation), "mcREPL annotation"));
    }

    private int[] declarationNameRange(Tree declaration, String name) {
        int begin = start(unit, positions, declaration);
        int finish = end(unit, positions, declaration);
        boolean first = declaration instanceof ClassTree;
        if (declaration instanceof MethodTree) {
            MethodTree method = (MethodTree) declaration;
            if (method.getBody() != null) finish = start(unit, positions, method.getBody());
        } else if (declaration instanceof VariableTree) {
            VariableTree variable = (VariableTree) declaration;
            if (variable.getInitializer() != null) finish = start(unit, positions, variable.getInitializer());
        }
        List<int[]> matches = identifierMatches(source, begin, finish, name);
        if (matches.isEmpty()) {
            throw new IllegalArgumentException(location(unit, positions, declaration)
                + ": cannot locate variant declaration name " + name);
        }
        return first ? matches.get(0) : matches.get(matches.size() - 1);
    }

    private static List<int[]> identifierMatches(String source, int begin, int finish, String wanted) {
        List<int[]> matches = new ArrayList<int[]>();
        int index = begin;
        while (index < finish) {
            char value = source.charAt(index);
            if (value == '/' && index + 1 < finish && source.charAt(index + 1) == '/') {
                index += 2;
                while (index < finish && source.charAt(index) != '\n' && source.charAt(index) != '\r') index++;
            } else if (value == '/' && index + 1 < finish && source.charAt(index + 1) == '*') {
                index += 2;
                while (index + 1 < finish
                    && !(source.charAt(index) == '*' && source.charAt(index + 1) == '/')) index++;
                index = Math.min(finish, index + 2);
            } else if (value == '"' || value == '\'') {
                char quote = value;
                index++;
                while (index < finish) {
                    char current = source.charAt(index++);
                    if (current == '\\' && index < finish) index++;
                    else if (current == quote) break;
                }
            } else if (Character.isJavaIdentifierStart(value)) {
                int start = index++;
                while (index < finish && Character.isJavaIdentifierPart(source.charAt(index))) index++;
                if (wanted.equals(source.substring(start, index))) matches.add(new int[] {start, index});
            } else {
                index++;
            }
        }
        return matches;
    }

    private static ModifiersTree modifiers(Tree declaration) {
        if (declaration instanceof ClassTree) return ((ClassTree) declaration).getModifiers();
        if (declaration instanceof MethodTree) return ((MethodTree) declaration).getModifiers();
        if (declaration instanceof VariableTree) return ((VariableTree) declaration).getModifiers();
        return null;
    }

    private static String declarationName(Tree declaration) {
        if (declaration instanceof ClassTree) return ((ClassTree) declaration).getSimpleName().toString();
        if (declaration instanceof MethodTree) {
            String name = ((MethodTree) declaration).getName().toString();
            return "<init>".equals(name) ? null : name;
        }
        if (declaration instanceof VariableTree) return ((VariableTree) declaration).getName().toString();
        return null;
    }

    private static AnnotationTree annotation(
        ModifiersTree modifiers,
        String simpleName,
        Map<String, String> imports) {
        AnnotationTree found = null;
        for (AnnotationTree candidate : modifiers.getAnnotations()) {
            if (!recognized(candidate, simpleName, imports)) continue;
            if (found != null) throw new IllegalArgumentException("duplicate @" + simpleName + " annotation");
            found = candidate;
        }
        return found;
    }

    private static boolean recognized(
        AnnotationTree annotation,
        String simpleName,
        Map<String, String> imports) {
        String name = annotation.getAnnotationType().toString();
        return (API + simpleName).equals(name)
            || (simpleName.equals(name) && (API + simpleName).equals(imports.get(simpleName)));
    }

    private static Map<String, ExpressionTree> arguments(AnnotationTree annotation, String positionalName) {
        Map<String, ExpressionTree> result = new LinkedHashMap<String, ExpressionTree>();
        for (ExpressionTree expression : annotation.getArguments()) {
            String name = positionalName;
            ExpressionTree value = expression;
            if (expression instanceof AssignmentTree) {
                AssignmentTree assignment = (AssignmentTree) expression;
                name = assignment.getVariable().toString();
                value = assignment.getExpression();
            }
            if (result.put(name, value) != null) {
                throw new IllegalArgumentException("duplicate annotation argument " + name);
            }
        }
        return result;
    }

    private static String requiredString(
        Map<String, ExpressionTree> values,
        String name,
        String label) {
        ExpressionTree value = values.get(name);
        if (value == null) throw new IllegalArgumentException(label + " is required");
        return string(value, label);
    }

    private static String optionalString(
        Map<String, ExpressionTree> values,
        String name,
        String fallback) {
        ExpressionTree value = values.get(name);
        return value == null ? fallback : string(value, name);
    }

    private static String string(ExpressionTree value, String label) {
        if (value.getKind() != Tree.Kind.STRING_LITERAL) {
            throw new IllegalArgumentException(label + " must be a string literal");
        }
        Object literal = ((com.sun.source.tree.LiteralTree) value).getValue();
        return literal == null ? "" : String.valueOf(literal).trim();
    }

    private static Set<String> strings(
        ExpressionTree value,
        Set<String> fallback,
        Set<String> allowed,
        String label) {
        if (value == null) return fallback;
        List<? extends ExpressionTree> expressions;
        if (value instanceof NewArrayTree) {
            expressions = ((NewArrayTree) value).getInitializers();
            if (expressions == null) throw new IllegalArgumentException(label + " must have array initializers");
        } else {
            expressions = Collections.singletonList(value);
        }
        LinkedHashSet<String> result = new LinkedHashSet<String>();
        for (ExpressionTree expression : expressions) {
            String item = string(expression, label).toLowerCase(Locale.ROOT);
            if ("any".equals(item)) item = "*";
            if ("none".equals(item)) item = "vanilla";
            if ("dedicated-server".equals(item)) item = "server";
            if (item.isEmpty()) throw new IllegalArgumentException(label + " contains an empty selector");
            if (!allowed.contains(item)) {
                throw new IllegalArgumentException(label + " contains unsupported selector " + item
                    + "; expected one of " + allowed);
            }
            result.add(item);
        }
        if (result.isEmpty()) throw new IllegalArgumentException(label + " cannot be empty");
        if (result.contains("*") && result.size() != 1) {
            throw new IllegalArgumentException(label + " cannot combine * with specific values");
        }
        return Collections.unmodifiableSet(result);
    }

    private static void requireOnly(
        Map<String, ExpressionTree> values,
        String label,
        String... permitted) {
        Set<String> allowed = new LinkedHashSet<String>(Arrays.asList(permitted));
        for (String name : values.keySet()) {
            if (!allowed.contains(name)) {
                throw new IllegalArgumentException(label + " has unknown argument " + name
                    + "; expected one of " + allowed);
            }
        }
    }

    private static String normalizeMapping(String value, String label) {
        String mapping = value.trim().toLowerCase(Locale.ROOT);
        if (mapping.isEmpty()) return "";
        if (!"runtime".equals(mapping) && !"mojmap".equals(mapping) && !"yarn".equals(mapping)
            && !"mcp".equals(mapping) && !"feather".equals(mapping)) {
            throw new IllegalArgumentException(label + " has unsupported namespace " + value);
        }
        return mapping;
    }

    private static int start(CompilationUnitTree unit, SourcePositions positions, Tree tree) {
        long value = positions.getStartPosition(unit, tree);
        if (value < 0L || value > Integer.MAX_VALUE) throw new IllegalArgumentException("missing source start");
        return (int) value;
    }

    private static int end(CompilationUnitTree unit, SourcePositions positions, Tree tree) {
        long value = positions.getEndPosition(unit, tree);
        if (value < 0L || value > Integer.MAX_VALUE) throw new IllegalArgumentException("missing source end");
        return (int) value;
    }

    private static IllegalArgumentException error(
        String fileName,
        CompilationUnitTree unit,
        SourcePositions positions,
        Tree tree,
        String message) {
        return new IllegalArgumentException(location(fileName, unit, positions, tree) + ": " + message);
    }

    private static String location(CompilationUnitTree unit, SourcePositions positions, Tree tree) {
        String name = unit.getSourceFile() == null ? "<source>" : new File(unit.getSourceFile().getName()).getName();
        return location(name, unit, positions, tree);
    }

    private static String location(
        String fileName,
        CompilationUnitTree unit,
        SourcePositions positions,
        Tree tree) {
        long offset = positions.getStartPosition(unit, tree);
        long line = offset < 0L ? -1L : unit.getLineMap().getLineNumber(offset);
        return line < 0L ? fileName : fileName + ':' + line;
    }

    private static String syntaxErrors(DiagnosticCollector<JavaFileObject> diagnostics) {
        StringBuilder result = new StringBuilder();
        for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
            if (diagnostic.getKind() != Diagnostic.Kind.ERROR) continue;
            if (result.length() > 0) result.append('\n');
            if (diagnostic.getLineNumber() >= 0L) result.append(diagnostic.getLineNumber()).append(": ");
            result.append(diagnostic.getMessage(Locale.ROOT));
        }
        return result.toString();
    }

    private static String apply(String source, List<Edit> supplied) {
        List<Edit> deletes = new ArrayList<Edit>();
        for (Edit edit : supplied) if (edit.deletion) deletes.add(edit);
        List<Edit> edits = new ArrayList<Edit>();
        for (Edit edit : supplied) {
            boolean contained = false;
            if (!edit.deletion) {
                for (Edit deletion : deletes) {
                    if (deletion.start <= edit.start && deletion.end >= edit.end) {
                        contained = true;
                        break;
                    }
                }
            }
            if (!contained) edits.add(edit);
        }
        Collections.sort(edits, new Comparator<Edit>() {
            @Override
            public int compare(Edit left, Edit right) {
                int byStart = Integer.compare(right.start, left.start);
                if (byStart != 0) return byStart;
                return Integer.compare(right.end, left.end);
            }
        });
        StringBuilder result = new StringBuilder(source);
        int previousStart = source.length();
        for (Edit edit : edits) {
            if (edit.start < 0 || edit.end < edit.start || edit.end > source.length()) {
                throw new IllegalArgumentException("invalid source edit " + edit.label);
            }
            if (edit.end > previousStart) {
                throw new IllegalArgumentException("overlapping universal source edits near " + edit.label);
            }
            result.replace(edit.start, edit.end, edit.replacement);
            previousStart = edit.start;
        }
        return result.toString();
    }

    static final class Target {
        final String version;
        final String loader;
        final String side;

        Target(String version, String loader, String side) {
            if (version == null || !VERSION.matcher(version).matches()) {
                throw new IllegalArgumentException("target has invalid release version " + version);
            }
            this.version = version;
            this.loader = normalize(loader, "loader");
            this.side = normalize(side, "side");
        }

        private static String normalize(String value, String label) {
            if (value == null || value.trim().isEmpty()) throw new IllegalArgumentException("target " + label + " is empty");
            String result = value.trim().toLowerCase(Locale.ROOT);
            if ("none".equals(result)) result = "vanilla";
            if ("dedicated-server".equals(result)) result = "server";
            return result;
        }

        @Override
        public String toString() {
            return version + '/' + loader + '/' + side;
        }
    }

    static final class Descriptor {
        final Selector targets;
        final String defaultMapping;
        final List<MappingRule> mappings;

        Descriptor(Selector targets, String defaultMapping, List<MappingRule> mappings) {
            this.targets = targets;
            this.defaultMapping = defaultMapping;
            this.mappings = Collections.unmodifiableList(new ArrayList<MappingRule>(mappings));
        }

        String mappingFor(Target target, String fileName) {
            MappingRule selected = null;
            for (MappingRule rule : mappings) {
                if (!rule.selector.matches(target)) continue;
                if (selected != null) {
                    throw new IllegalArgumentException(fileName + ": target " + target
                        + " matches overlapping @SourceMapping rules at " + selected.location
                        + " and " + rule.location);
                }
                selected = rule;
            }
            if (selected != null) return selected.mapping;
            if (!defaultMapping.isEmpty()) return defaultMapping;
            throw new IllegalArgumentException(fileName + ": target " + target
                + " has no @SourceMapping and @ReplTarget has no defaultMapping");
        }
    }

    static final class Specialized {
        final String source;
        final String sourceMapping;
        final Target target;

        Specialized(String source, String sourceMapping, Target target) {
            this.source = source;
            this.sourceMapping = sourceMapping;
            this.target = target;
        }
    }

    static final class Selector {
        final VersionRange versions;
        final Set<String> loaders;
        final Set<String> sides;

        Selector(VersionRange versions, Set<String> loaders, Set<String> sides) {
            this.versions = versions;
            this.loaders = loaders;
            this.sides = sides;
        }

        boolean matches(Target target) {
            return versions.contains(target.version)
                && (loaders.contains("*") || loaders.contains(target.loader))
                && (sides.contains("*") || sides.contains(target.side));
        }

        @Override
        public String toString() {
            return versions + " loaders=" + loaders + " sides=" + sides;
        }
    }

    static final class VersionRange {
        final String lower;
        final String upper;
        final boolean includeLower;
        final boolean includeUpper;

        VersionRange(String lower, String upper, boolean includeLower, boolean includeUpper) {
            this.lower = lower;
            this.upper = upper;
            this.includeLower = includeLower;
            this.includeUpper = includeUpper;
        }

        static VersionRange parse(String supplied, boolean closed, String label) {
            String value = supplied == null ? "" : supplied.trim();
            if (VERSION.matcher(value).matches()) return new VersionRange(value, value, true, true);
            if (value.length() < 3) throw new IllegalArgumentException(label + " has invalid range " + supplied);
            char opening = value.charAt(0);
            char closing = value.charAt(value.length() - 1);
            if ((opening != '[' && opening != '(') || (closing != ']' && closing != ')')) {
                throw new IllegalArgumentException(label + " has invalid range " + supplied);
            }
            String[] bounds = value.substring(1, value.length() - 1).split(",", -1);
            if (bounds.length != 2) throw new IllegalArgumentException(label + " has invalid range " + supplied);
            String lower = bounds[0].trim();
            String upper = bounds[1].trim();
            if (closed && (lower.isEmpty() || upper.isEmpty())) {
                throw new IllegalArgumentException(label + " must have closed lower and upper bounds");
            }
            if (!lower.isEmpty() && !VERSION.matcher(lower).matches()) {
                throw new IllegalArgumentException(label + " has invalid lower release " + lower);
            }
            if (!upper.isEmpty() && !VERSION.matcher(upper).matches()) {
                throw new IllegalArgumentException(label + " has invalid upper release " + upper);
            }
            if (!lower.isEmpty() && !upper.isEmpty()) {
                int order = compareVersions(lower, upper);
                if (order > 0 || (order == 0 && (opening == '(' || closing == ')'))) {
                    throw new IllegalArgumentException(label + " is empty or reversed: " + supplied);
                }
            }
            return new VersionRange(lower, upper, opening == '[', closing == ']');
        }

        boolean contains(String version) {
            if (!lower.isEmpty()) {
                int comparison = compareVersions(version, lower);
                if (comparison < 0 || (comparison == 0 && !includeLower)) return false;
            }
            if (!upper.isEmpty()) {
                int comparison = compareVersions(version, upper);
                if (comparison > 0 || (comparison == 0 && !includeUpper)) return false;
            }
            return true;
        }

        @Override
        public String toString() {
            return (includeLower ? "[" : "(") + lower + ',' + upper + (includeUpper ? "]" : ")");
        }
    }

    private static int compareVersions(String left, String right) {
        String[] leftParts = left.split("\\.");
        String[] rightParts = right.split("\\.");
        int length = Math.max(leftParts.length, rightParts.length);
        for (int index = 0; index < length; index++) {
            int leftValue = index < leftParts.length ? Integer.parseInt(leftParts[index]) : 0;
            int rightValue = index < rightParts.length ? Integer.parseInt(rightParts[index]) : 0;
            if (leftValue != rightValue) return leftValue < rightValue ? -1 : 1;
        }
        return 0;
    }

    private static final class MappingRule {
        final Selector selector;
        final String mapping;
        final String location;

        MappingRule(Selector selector, String mapping, String location) {
            this.selector = selector;
            this.mapping = mapping;
            this.location = location;
        }
    }

    private static final class Edit {
        final int start;
        final int end;
        final String replacement;
        final boolean deletion;
        final String label;

        private Edit(int start, int end, String replacement, boolean deletion, String label) {
            this.start = start;
            this.end = end;
            this.replacement = replacement;
            this.deletion = deletion;
            this.label = label;
        }

        static Edit delete(int start, int end, String label) {
            return new Edit(start, end, "", true, label);
        }

        static Edit replace(int start, int end, String replacement, String label) {
            return new Edit(start, end, replacement, false, label);
        }
    }

    private static final class StringSource extends SimpleJavaFileObject {
        private final String source;

        StringSource(String fileName, String source) {
            super(new File(fileName).toURI(), JavaFileObject.Kind.SOURCE);
            this.source = source;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return source;
        }
    }
}
