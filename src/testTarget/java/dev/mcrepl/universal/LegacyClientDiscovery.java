package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Discovers old obfuscated client loop candidates from launcher-reachable bytecode shapes. */
public final class LegacyClientDiscovery {
    private static final String MAIN = "net/minecraft/client/main/Main.class";

    private LegacyClientDiscovery() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length < 2) {
            throw new IllegalArgumentException(
                "usage: LegacyClientDiscovery <output.json> <label=client.jar>...");
        }
        List<Map<String, Object>> versions = new ArrayList<Map<String, Object>>();
        for (int index = 1; index < arguments.length; index++) {
            int equals = arguments[index].indexOf('=');
            if (equals <= 0) throw new IllegalArgumentException("expected label=path");
            versions.add(inspect(
                arguments[index].substring(0, equals),
                new File(arguments[index].substring(equals + 1))));
        }
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("schema", Integer.valueOf(1));
        root.put("versions", versions);
        File output = new File(arguments[0]);
        File parent = output.getParentFile();
        if (parent != null) Files.createDirectories(parent.toPath());
        Files.write(output.toPath(), Json.encode(root).getBytes(StandardCharsets.UTF_8));
        System.out.println("legacy client discovery=" + output.getCanonicalPath());
        for (Map<String, Object> version : versions) {
            System.out.println(version.get("label") + " candidates=" + version.get("candidates"));
        }
    }

    private static Map<String, Object> inspect(String label, File source) throws Exception {
        JarFile jar = new JarFile(source);
        try {
            byte[] main = read(jar, MAIN);
            final Set<String> referenced = new LinkedHashSet<String>();
            final Map<String, Set<String>> launcherCalls =
                new LinkedHashMap<String, Set<String>>();
            new ClassReader(main).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public FieldVisitor visitField(
                    int access, String name, String descriptor, String signature, Object value) {
                    addType(referenced, Type.getType(descriptor));
                    return null;
                }

                @Override
                public MethodVisitor visitMethod(
                    int access, String name, String descriptor, String signature, String[] exceptions) {
                    addType(referenced, Type.getMethodType(descriptor));
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitTypeInsn(int opcode, String type) {
                            referenced.add(type);
                        }

                        @Override
                        public void visitFieldInsn(
                            int opcode, String owner, String fieldName, String fieldDescriptor) {
                            referenced.add(owner);
                            addType(referenced, Type.getType(fieldDescriptor));
                        }

                        @Override
                        public void visitMethodInsn(
                            int opcode, String owner, String methodName,
                            String methodDescriptor, boolean isInterface) {
                            referenced.add(owner);
                            addType(referenced, Type.getMethodType(methodDescriptor));
                            Set<String> calls = launcherCalls.get(owner);
                            if (calls == null) {
                                calls = new LinkedHashSet<String>();
                                launcherCalls.put(owner, calls);
                            }
                            calls.add(methodName + methodDescriptor);
                        }

                        @Override
                        public void visitLdcInsn(Object value) {
                            if (value instanceof Type) addType(referenced, (Type) value);
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

            List<Map<String, Object>> candidates = new ArrayList<Map<String, Object>>();
            for (String owner : referenced) {
                JarEntry entry = jar.getJarEntry(owner + ".class");
                if (entry == null) continue;
                byte[] bytes = readAll(jar.getInputStream(entry));
                Candidate candidate = analyze(bytes);
                if (candidate.methods.size() < 50) continue;
                Set<String> roots = launcherCalls.get(owner);
                candidates.add(candidate.report(
                    roots == null ? Collections.<String>emptySet() : roots));
            }
            Collections.sort(candidates, new Comparator<Map<String, Object>>() {
                @Override
                public int compare(Map<String, Object> left, Map<String, Object> right) {
                    int methods = ((Number) right.get("methodCount")).intValue()
                        - ((Number) left.get("methodCount")).intValue();
                    return methods != 0 ? methods : String.valueOf(left.get("className"))
                        .compareTo(String.valueOf(right.get("className")));
                }
            });
            if (candidates.size() > 8) {
                candidates = new ArrayList<Map<String, Object>>(candidates.subList(0, 8));
            }
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("label", label);
            result.put("source", source.getCanonicalPath());
            result.put("launcherReferenceCount", Integer.valueOf(referenced.size()));
            result.put("candidates", candidates);
            return result;
        } finally {
            jar.close();
        }
    }

    private static Candidate analyze(byte[] bytes) {
        final Candidate result = new Candidate();
        ClassReader reader = new ClassReader(bytes);
        result.className = reader.getClassName();
        for (String iface : reader.getInterfaces()) {
            if ("java/lang/Runnable".equals(iface)) result.runnable = true;
        }
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access, final String name, final String descriptor,
                String signature, String[] exceptions) {
                final String key = name + descriptor;
                if ("run".equals(name) && "()V".equals(descriptor)) result.hasRun = true;
                final MethodShape shape = new MethodShape(key);
                result.methods.put(key, shape);
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitInsn(int opcode) { shape.instructions++; }
                    @Override
                    public void visitIntInsn(int opcode, int operand) { shape.instructions++; }
                    @Override
                    public void visitVarInsn(int opcode, int variable) { shape.instructions++; }
                    @Override
                    public void visitTypeInsn(int opcode, String type) { shape.instructions++; }
                    @Override
                    public void visitFieldInsn(
                        int opcode, String owner, String calledName, String calledDescriptor) {
                        shape.instructions++;
                    }
                    @Override
                    public void visitJumpInsn(int opcode, org.objectweb.asm.Label label) {
                        shape.instructions++;
                    }
                    @Override
                    public void visitLdcInsn(Object value) { shape.instructions++; }
                    @Override
                    public void visitIincInsn(int variable, int increment) { shape.instructions++; }
                    @Override
                    public void visitMethodInsn(
                        int opcode, String owner, String calledName,
                        String calledDescriptor, boolean isInterface) {
                        shape.instructions++;
                        if (result.className.equals(owner)) {
                            String target = calledName + calledDescriptor;
                            Integer count = shape.selfCalls.get(target);
                            shape.selfCalls.put(target,
                                Integer.valueOf(count == null ? 1 : count.intValue() + 1));
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return result;
    }

    private static void addType(Set<String> result, Type type) {
        if (type.getSort() == Type.ARRAY) addType(result, type.getElementType());
        else if (type.getSort() == Type.OBJECT) result.add(type.getInternalName());
        else if (type.getSort() == Type.METHOD) {
            addType(result, type.getReturnType());
            for (Type argument : type.getArgumentTypes()) addType(result, argument);
        }
    }

    private static byte[] read(JarFile jar, String entryName) throws IOException {
        JarEntry entry = jar.getJarEntry(entryName);
        if (entry == null) throw new IOException(entryName + " not found in " + jar.getName());
        return readAll(jar.getInputStream(entry));
    }

    private static byte[] readAll(InputStream input) throws IOException {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
            return output.toByteArray();
        } finally {
            input.close();
        }
    }

    private static final class Candidate {
        String className;
        boolean runnable;
        boolean hasRun;
        final Map<String, MethodShape> methods = new LinkedHashMap<String, MethodShape>();

        Map<String, Object> report(Set<String> roots) {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("className", className);
            result.put("methodCount", Integer.valueOf(methods.size()));
            result.put("launcherCalls", roots);
            List<Map<String, Object>> reachable = new ArrayList<Map<String, Object>>();
            Set<String> frontier = new LinkedHashSet<String>(roots);
            Set<String> visited = new LinkedHashSet<String>();
            for (int depth = 0; depth <= 4 && !frontier.isEmpty(); depth++) {
                Set<String> next = new LinkedHashSet<String>();
                for (String method : frontier) {
                    if (!visited.add(method)) continue;
                    addShape(reachable, method, depth);
                    MethodShape shape = methods.get(method);
                    if (shape != null) next.addAll(shape.selfCalls.keySet());
                }
                frontier = next;
            }
            result.put("reachable", reachable);
            return result;
        }

        private void addShape(List<Map<String, Object>> output, String method, int depth) {
            MethodShape shape = methods.get(method);
            if (shape == null) return;
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("depth", Integer.valueOf(depth));
            row.put("method", method);
            row.put("instructions", Integer.valueOf(shape.instructions));
            row.put("selfCalls", shape.selfCalls);
            output.add(row);
        }
    }

    private static final class MethodShape {
        final String method;
        int instructions;
        final Map<String, Integer> selfCalls = new LinkedHashMap<String, Integer>();

        MethodShape(String method) { this.method = method; }
    }
}
