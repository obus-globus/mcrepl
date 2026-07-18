package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Inventories mapped client-tick evidence from official client JARs without loading Minecraft. */
public final class ClientHookInventory {
    private static final String NAMED_OWNER = "net/minecraft/client/Minecraft";
    private static final String NAMED_METHOD = "tick";
    private static final String TICK_DESCRIPTOR = "()V";

    private ClientHookInventory() {}

    @SuppressWarnings("unchecked")
    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 2) {
            throw new IllegalArgumentException(
                "usage: ClientHookInventory <input.json> <output.json>");
        }
        Map<String, Object> input = Json.decodeObject(
            new String(Files.readAllBytes(new File(arguments[0]).toPath()), StandardCharsets.UTF_8));
        Object rawVersions = input.get("versions");
        if (!(rawVersions instanceof List)) throw new IllegalArgumentException("input versions is not a list");

        List<Map<String, Object>> reports = new ArrayList<Map<String, Object>>();
        int resolved = 0;
        int supported = 0;
        for (Object raw : (List<Object>) rawVersions) {
            if (!(raw instanceof Map)) throw new IllegalArgumentException("input version is not an object");
            Map<String, Object> report = inspect((Map<String, Object>) raw);
            reports.add(report);
            if (!"unresolved-mappings".equals(report.get("status"))
                && !"catalog-structural".equals(report.get("mappingKind"))) resolved++;
            if ("supported".equals(report.get("status"))) supported++;
        }

        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("schema", Integer.valueOf(1));
        root.put("namedTarget", NAMED_OWNER.replace('/', '.') + "." + NAMED_METHOD + TICK_DESCRIPTOR);
        root.put("catalogPlanCount", Integer.valueOf(HookPlan.clientPlans().size()));
        root.put("mappingResolved", Integer.valueOf(resolved));
        root.put("supported", Integer.valueOf(supported));
        root.put("total", Integer.valueOf(reports.size()));
        root.put("versions", reports);

        File output = new File(arguments[1]);
        File parent = output.getParentFile();
        if (parent != null) Files.createDirectories(parent.toPath());
        Files.write(output.toPath(), Json.encode(root).getBytes(StandardCharsets.UTF_8));
        System.out.println("client hook inventory=" + output.getCanonicalPath());
        for (Map<String, Object> report : reports) {
            System.out.println(report.get("label") + " " + report.get("status")
                + " target=" + report.get("targetClass") + "." + report.get("targetMethod")
                + TICK_DESCRIPTOR + " matches=" + report.get("matchedPlans"));
        }
        System.out.println("mapping-resolved=" + resolved + "/" + reports.size()
            + " supported=" + supported + "/" + reports.size());
    }

    private static Map<String, Object> inspect(Map<String, Object> input) throws Exception {
        String label = required(input, "label");
        String sourcePath = required(input, "source");
        String mappingKind = required(input, "mappingKind");
        Map<String, Object> report = new LinkedHashMap<String, Object>();
        report.put("label", label);
        report.put("source", new File(sourcePath).getCanonicalPath());
        report.put("mappingKind", mappingKind);

        if ("unavailable".equals(mappingKind)) {
            report.put("status", "unresolved-mappings");
            report.put("matchedPlans", new ArrayList<String>());
            report.put("targetClass", null);
            report.put("targetMethod", null);
            return report;
        }

        String targetOwner;
        String targetMethod;
        if ("catalog-structural".equals(mappingKind)) {
            File source = new File(sourcePath);
            HookPlan selected = null;
            List<String> structuralMatches = new ArrayList<String>();
            for (HookPlan plan : HookPlan.clientPlans()) {
                if (!plan.id.contains("client-vanilla-obfuscated")) continue;
                byte[] candidate = tryLocate(source, plan.targetInternalName + ".class");
                if (candidate != null && plan.matches(candidate)) {
                    selected = plan;
                    structuralMatches.add(plan.id);
                }
            }
            if (structuralMatches.size() != 1) {
                report.put("status", structuralMatches.isEmpty() ? "unsupported" : "ambiguous");
                report.put("matchedPlans", structuralMatches);
                report.put("targetClass", null);
                report.put("targetMethod", null);
                return report;
            }
            targetOwner = selected.targetInternalName;
            targetMethod = selected.methodName;
            report.put("structuralCatalogPlan", selected.id);
        } else if ("identity".equals(mappingKind)) {
            targetOwner = NAMED_OWNER;
            targetMethod = NAMED_METHOD;
        } else if ("mojang-proguard".equals(mappingKind)) {
            NameMappings mappings = NameMappings.parseMojang(
                new File(required(input, "mappings")).toPath());
            NameMappings.View view = mappings.namedToObfuscated(null);
            targetOwner = view.map(NAMED_OWNER);
            targetMethod = view.mapMethodName(NAMED_OWNER, NAMED_METHOD, TICK_DESCRIPTOR);
        } else if ("legacy-yarn".equals(mappingKind)) {
            NameMappings intermediary = NameMappings.parseTinyV1(MappingArtifacts.readTiny(
                new File(required(input, "mappings")), "Legacy Fabric Intermediary " + label));
            NameMappings yarn = NameMappings.parseTinyV2(MappingArtifacts.readTiny(
                new File(required(input, "namedMappings")), "Legacy Yarn " + label),
                "intermediary", "named");
            NameMappings.View namedToIntermediary = yarn.obfuscatedToNamed(null);
            NameMappings.View intermediaryToOfficial = intermediary.obfuscatedToNamed(null);
            String namedOwner = "net/minecraft/client/MinecraftClient";
            String intermediaryOwner = namedToIntermediary.map(namedOwner);
            if (namedOwner.equals(intermediaryOwner)) {
                namedOwner = NAMED_OWNER;
                intermediaryOwner = namedToIntermediary.map(namedOwner);
            }
            if (namedOwner.equals(intermediaryOwner)) {
                throw new IOException("Legacy Yarn has no Minecraft client class mapping for " + label);
            }
            String intermediaryMethod = namedToIntermediary.mapMethodName(
                namedOwner, NAMED_METHOD, TICK_DESCRIPTOR);
            targetOwner = intermediaryToOfficial.map(intermediaryOwner);
            targetMethod = intermediaryToOfficial.mapMethodName(
                intermediaryOwner, intermediaryMethod, TICK_DESCRIPTOR);
        } else {
            throw new IllegalArgumentException("unknown mappingKind for " + label + ": " + mappingKind);
        }

        File source = new File(sourcePath);
        if (!source.isFile()) throw new IOException("client JAR not found: " + source);
        byte[] bytes = locate(source, targetOwner + ".class");
        ClassReader reader = new ClassReader(bytes);
        final List<String> callers = new ArrayList<String>();
        final int[] targetMethods = new int[1];
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                final String name,
                final String descriptor,
                String signature,
                String[] exceptions) {
                if (targetMethod.equals(name) && TICK_DESCRIPTOR.equals(descriptor)) targetMethods[0]++;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(
                        int opcode,
                        String owner,
                        String calledName,
                        String calledDescriptor,
                        boolean isInterface) {
                        if (targetOwner.equals(owner) && targetMethod.equals(calledName)
                            && TICK_DESCRIPTOR.equals(calledDescriptor)) {
                            callers.add(name + descriptor);
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

        List<String> matchedPlans = new ArrayList<String>();
        for (HookPlan plan : HookPlan.clientPlans()) {
            if (plan.matches(bytes)) matchedPlans.add(plan.id);
        }
        String status = targetMethods[0] != 1 ? "invalid-mapped-target"
            : matchedPlans.size() == 1 ? "supported"
            : matchedPlans.isEmpty() ? "unsupported" : "ambiguous";
        report.put("sourceSha256", sha256(Files.readAllBytes(source.toPath())));
        report.put("classSha256", sha256(bytes));
        report.put("classMajor", Integer.valueOf(reader.readUnsignedShort(6)));
        report.put("targetClass", targetOwner.replace('/', '.'));
        report.put("targetMethod", targetMethod);
        report.put("targetMethodCount", Integer.valueOf(targetMethods[0]));
        report.put("targetCallers", callers);
        report.put("recommendedPlan", "client-vanilla-obfuscated|"
            + targetOwner.replace('/', '.') + "|" + targetMethod + "|" + TICK_DESCRIPTOR);
        report.put("status", status);
        report.put("matchedPlans", matchedPlans);
        return report;
    }

    private static byte[] locate(File source, String entryName) throws IOException {
        JarFile jar = new JarFile(source);
        try {
            JarEntry entry = jar.getJarEntry(entryName);
            if (entry == null) throw new IOException(entryName + " not found in " + source);
            return readAll(jar.getInputStream(entry));
        } finally {
            jar.close();
        }
    }

    private static byte[] tryLocate(File source, String entryName) throws IOException {
        JarFile jar = new JarFile(source);
        try {
            JarEntry entry = jar.getJarEntry(entryName);
            return entry == null ? null : readAll(jar.getInputStream(entry));
        } finally {
            jar.close();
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

    private static String required(Map<String, Object> input, String key) {
        Object value = input.get(key);
        if (value == null || String.valueOf(value).isEmpty()) {
            throw new IllegalArgumentException("missing input " + key);
        }
        return String.valueOf(value);
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder result = new StringBuilder(digest.length * 2);
        for (byte value : digest) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }
}
