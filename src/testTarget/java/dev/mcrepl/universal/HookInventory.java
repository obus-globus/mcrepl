package dev.mcrepl.universal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayDeque;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Inventories exact hook evidence from official server JARs without loading Minecraft. */
public final class HookInventory {
    private static final String TARGET_ENTRY = "net/minecraft/server/MinecraftServer.class";
    private static final String RUN_METHOD = "run()V";
    private static final String SUPPLIER_TICK_DESCRIPTOR = "(Ljava/util/function/BooleanSupplier;)V";

    private HookInventory() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length < 2) {
            throw new IllegalArgumentException("usage: HookInventory <output.json> <label=server.jar>...");
        }
        List<Map<String, Object>> reports = new ArrayList<Map<String, Object>>();
        int supported = 0;
        for (int index = 1; index < arguments.length; index++) {
            int equals = arguments[index].indexOf('=');
            if (equals <= 0) throw new IllegalArgumentException("expected label=path: " + arguments[index]);
            String label = arguments[index].substring(0, equals);
            File source = new File(arguments[index].substring(equals + 1));
            Map<String, Object> report = inspect(label, source);
            reports.add(report);
            if ("supported".equals(report.get("status"))) supported++;
        }

        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("schema", Integer.valueOf(1));
        root.put("targetClass", TARGET_ENTRY.substring(0, TARGET_ENTRY.length() - 6).replace('/', '.'));
        root.put("catalogPlanCount", Integer.valueOf(HookPlan.serverPlans().size()));
        root.put("supported", Integer.valueOf(supported));
        root.put("total", Integer.valueOf(reports.size()));
        root.put("versions", reports);

        File output = new File(arguments[0]);
        File parent = output.getParentFile();
        if (parent != null) Files.createDirectories(parent.toPath());
        Files.write(output.toPath(), Json.encode(root).getBytes(StandardCharsets.UTF_8));
        System.out.println("hook inventory=" + output.getCanonicalPath());
        for (Map<String, Object> report : reports) {
            System.out.println(report.get("label") + " " + report.get("status")
                + " matches=" + report.get("matchedPlans") + " loop=" + report.get("loopFingerprint"));
        }
        System.out.println("supported=" + supported + "/" + reports.size());
    }

    private static Map<String, Object> inspect(String label, File source) throws Exception {
        if (!source.isFile()) throw new IOException("server JAR not found: " + source);
        LocatedClass located = locate(source);
        ClassReader reader = new ClassReader(located.bytes);

        final Set<String> methods = new LinkedHashSet<String>();
        final Map<String, Map<String, Integer>> outgoing =
            new LinkedHashMap<String, Map<String, Integer>>();
        final String owner = reader.getClassName();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                final String caller = name + descriptor;
                methods.add(caller);
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(
                        int opcode,
                        String calledOwner,
                        String calledName,
                        String calledDescriptor,
                        boolean isInterface) {
                        if (!owner.equals(calledOwner)) return;
                        String target = calledName + calledDescriptor;
                        Map<String, Integer> calls = outgoing.get(caller);
                        if (calls == null) {
                            calls = new LinkedHashMap<String, Integer>();
                            outgoing.put(caller, calls);
                        }
                        Integer count = calls.get(target);
                        calls.put(target, Integer.valueOf(count == null ? 1 : count.intValue() + 1));
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

        List<String> matchedPlans = new ArrayList<String>();
        for (HookPlan plan : HookPlan.serverPlans()) {
            if (plan.matches(located.bytes)) matchedPlans.add(plan.id);
        }
        List<Map<String, Object>> loopEdges = loopEdges(methods, outgoing);
        List<String> edgeFingerprintInput = new ArrayList<String>();
        for (Map<String, Object> edge : loopEdges) {
            edgeFingerprintInput.add(edge.get("caller") + "->" + edge.get("target")
                + "#" + edge.get("calls"));
        }

        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("label", label);
        report.put("source", source.getCanonicalPath());
        report.put("sourceSha256", sha256(Files.readAllBytes(source.toPath())));
        report.put("classLocation", located.location);
        report.put("classSha256", sha256(located.bytes));
        report.put("classMajor", Integer.valueOf(reader.readUnsignedShort(6)));
        report.put("status", matchedPlans.size() == 1 ? "supported"
            : matchedPlans.isEmpty() ? "unsupported" : "ambiguous");
        report.put("matchedPlans", matchedPlans);
        report.put("loopFingerprint", sha256(join(edgeFingerprintInput).getBytes(StandardCharsets.UTF_8)));
        report.put("loopEdges", loopEdges);
        return report;
    }

    private static List<Map<String, Object>> loopEdges(
        Set<String> methods,
        Map<String, Map<String, Integer>> outgoing) {
        Map<String, Integer> depths = new LinkedHashMap<String, Integer>();
        ArrayDeque<String> queue = new ArrayDeque<String>();
        if (methods.contains(RUN_METHOD)) {
            depths.put(RUN_METHOD, Integer.valueOf(0));
            queue.add(RUN_METHOD);
        }
        for (Map.Entry<String, Map<String, Integer>> caller : outgoing.entrySet()) {
            for (String target : caller.getValue().keySet()) {
                if (!target.endsWith(SUPPLIER_TICK_DESCRIPTOR)) continue;
                if (!depths.containsKey(caller.getKey())) {
                    depths.put(caller.getKey(), Integer.valueOf(0));
                    queue.addLast(caller.getKey());
                }
                break;
            }
        }
        if (queue.isEmpty()) return Collections.emptyList();
        List<Map<String, Object>> edges = new ArrayList<Map<String, Object>>();
        while (!queue.isEmpty()) {
            String caller = queue.removeFirst();
            int depth = depths.get(caller).intValue();
            Map<String, Integer> calls = outgoing.get(caller);
            if (calls == null) continue;
            for (Map.Entry<String, Integer> call : calls.entrySet()) {
                Map<String, Object> edge = new LinkedHashMap<String, Object>();
                edge.put("depth", Integer.valueOf(depth));
                edge.put("caller", caller);
                edge.put("target", call.getKey());
                edge.put("calls", call.getValue());
                edges.add(edge);
                if (depth < 1 && methods.contains(call.getKey()) && !depths.containsKey(call.getKey())) {
                    depths.put(call.getKey(), Integer.valueOf(depth + 1));
                    queue.addLast(call.getKey());
                }
            }
        }
        Collections.sort(edges, new Comparator<Map<String, Object>>() {
            @Override
            public int compare(Map<String, Object> left, Map<String, Object> right) {
                int caller = String.valueOf(left.get("caller")).compareTo(String.valueOf(right.get("caller")));
                return caller != 0 ? caller
                    : String.valueOf(left.get("target")).compareTo(String.valueOf(right.get("target")));
            }
        });
        return edges;
    }

    private static LocatedClass locate(File source) throws IOException {
        JarFile jar = new JarFile(source);
        try {
            JarEntry direct = jar.getJarEntry(TARGET_ENTRY);
            if (direct != null) return new LocatedClass(readAll(jar.getInputStream(direct)), TARGET_ENTRY);
            java.util.Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (!entry.getName().endsWith(".jar")) continue;
                byte[] nested = readAll(jar.getInputStream(entry));
                byte[] target = locateNested(nested);
                if (target != null) return new LocatedClass(target, entry.getName() + "!/" + TARGET_ENTRY);
            }
        } finally {
            jar.close();
        }
        throw new IOException(TARGET_ENTRY + " not found in " + source);
    }

    private static byte[] locateNested(byte[] archive) throws IOException {
        ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(archive));
        try {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                if (TARGET_ENTRY.equals(entry.getName())) return readAll(input);
            }
            return null;
        } finally {
            input.close();
        }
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

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder result = new StringBuilder(digest.length * 2);
        for (byte value : digest) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static String join(List<String> values) {
        StringBuilder result = new StringBuilder();
        for (String value : values) {
            if (result.length() > 0) result.append('\n');
            result.append(value);
        }
        return result.toString();
    }

    private static final class LocatedClass {
        final byte[] bytes;
        final String location;

        LocatedClass(byte[] bytes, String location) {
            this.bytes = bytes;
            this.location = location;
        }
    }
}
