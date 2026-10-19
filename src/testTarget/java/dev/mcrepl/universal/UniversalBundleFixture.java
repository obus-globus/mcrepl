package dev.mcrepl.universal;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Launchless deterministic-bundle, selector, integrity, and Java-baseline proofs. */
public final class UniversalBundleFixture {
    private static final String SOURCE_HASH =
        "0000000000000000000000000000000000000000000000000000000000000000";

    private UniversalBundleFixture() {}

    public static void main(String[] arguments) throws Exception {
        UniversalBundle.Variant old = variant(
            "1.7.10", "forge", "client", "forge-srg:1.7.10", 8,
            "fixture.Legacy", "legacy", false);
        UniversalBundle.Variant modern = variant(
            "1.21.4", "fabric", "server", "intermediary", 21,
            "fixture.Modern", "modern", true, "server-main");
        byte[] first = UniversalBundle.pack(SOURCE_HASH, "fixture-catalog", Arrays.asList(modern, old));
        byte[] second = UniversalBundle.pack(SOURCE_HASH, "fixture-catalog", Arrays.asList(old, modern));
        check(Arrays.equals(first, second), "bundle bytes are deterministic regardless of input order");
        check(first.length > 12
                && first[0] == 'M' && first[1] == 'C' && first[2] == 'R'
                && first[3] == 'E' && first[4] == 'P' && first[5] == 'L'
                && first[6] == 3 && first[7] == '\n',
            "bundle uses the version 3 XZ envelope");
        check(first.length > 18
                && (first[12] & 0xff) == 0xfd && first[13] == '7' && first[14] == 'z'
                && first[15] == 'X' && first[16] == 'Z' && first[17] == 0,
            "bundle payload has XZ stream magic");
        check(!new String(first, StandardCharsets.ISO_8859_1).contains("class UniversalFixture"),
            "bundle does not contain source");
        verifySharedLayers(first);
        expectFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalBundle.entryClass(first);
            }
        }, "do not share one lifecycle entry class");

        UniversalBundle.Variant sharedOld = variant(
            "1.7.10", "forge", "client", "forge-srg:1.7.10", 8,
            "fixture.Shared", "shared-old", false);
        UniversalBundle.Variant sharedModern = variant(
            "1.21.4", "fabric", "server", "intermediary", 21,
            "fixture.Shared", "shared-modern", false);
        byte[] lifecycleBundle = UniversalBundle.pack(
            SOURCE_HASH, "fixture-catalog", Arrays.asList(sharedOld, sharedModern));
        check("fixture.Shared".equals(UniversalBundle.entryClass(lifecycleBundle)),
            "bundle exposes one target-independent lifecycle identity");

        UniversalBundle.Selected selectedOld = UniversalBundle.select(
            first, target("1.7.10", "forge", "client", "forge-srg:1.7.10", 8));
        check("fixture.Legacy".equals(selectedOld.entryClass), "old entry class");
        check(selectedOld.selector.contains("1.7.10/forge/client"), "old selector report");
        SubmissionArchive.Decoded decodedOld = SubmissionArchive.decode(selectedOld.submissionArchive, 8);
        check(decodedOld.classes.containsKey("fixture.Legacy"), "old class selected");
        check(Arrays.equals("shared-resource".getBytes(StandardCharsets.UTF_8),
            decodedOld.resources.get("fixture/shared.txt")), "old resource selected");

        UniversalBundle.Selected selectedModern = UniversalBundle.select(
            first, target("1.21.4", "fabric", "dedicated-server", "intermediary", 21));
        check("fixture.Modern".equals(selectedModern.entryClass), "modern entry class");
        SubmissionArchive.Decoded decodedModern = SubmissionArchive.decode(
            selectedModern.submissionArchive, 21);
        check(decodedModern.classes.containsKey("fixture.Modern"), "modern class selected");
        check(Arrays.equals("shared-resource".getBytes(StandardCharsets.UTF_8),
            decodedModern.resources.get("fixture/shared.txt")), "modern resource selected");
        check(selectedModern.requirements.instrumentation && selectedModern.requirements.mixinApi == 1,
            "Mixin variant preserves exact execution requirements");
        check(selectedOld.declaredMode == null, "undeclared entry lane");
        check("server-main".equals(selectedModern.declaredMode), "@ReplMode lane read from entry class");
        check("client-main".equals(ExecutionModes.select(
                "0", "fixture.Modern", "client-main", "server-main", true, "async")),
            "explicit --mode wins");
        check("server-main".equals(ExecutionModes.select(
                "0", "fixture.Modern", null, "server-main", true, "client-main")),
            "@ReplMode beats the installed lane");
        check("client-main".equals(ExecutionModes.select(
                "0", "fixture.Modern", null, null, true, "client-main")),
            "replacement keeps the installed lane");
        check("async".equals(ExecutionModes.select(
                "0", "fixture.Modern", null, null, false, "client-main")),
            "fresh install defaults to async");

        expectFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalBundle.select(first, target(
                    "1.20.1", "fabric", "client", "intermediary", 17));
            }
        }, "no variant");
        expectFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalBundle.select(first, target(
                    "1.21.4", "fabric", "server", "intermediary", 17));
            }
        }, "requires Java 21");

        final byte[] corrupt = first.clone();
        corrupt[corrupt.length / 2] ^= 1;
        expectAnyFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalBundle.select(corrupt, target(
                    "1.7.10", "forge", "client", "forge-srg:1.7.10", 8));
            }
        });
        final byte[] legacyMagic = first.clone();
        legacyMagic[0] = 'P';
        legacyMagic[1] = 'K';
        expectFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalBundle.select(legacyMagic, target(
                    "1.7.10", "forge", "client", "forge-srg:1.7.10", 8));
            }
        }, "magic");
        final byte[] versionTwo = first.clone();
        versionTwo[6] = 2;
        expectFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalBundle.select(versionTwo, target(
                    "1.7.10", "forge", "client", "forge-srg:1.7.10", 8));
            }
        }, "magic");
        final byte[] falseLength = first.clone();
        falseLength[8] = 0;
        falseLength[9] = 0;
        falseLength[10] = 0;
        falseLength[11] = 1;
        expectFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalBundle.select(falseLength, target(
                    "1.7.10", "forge", "client", "forge-srg:1.7.10", 8));
            }
        }, "declared size");
        final byte[] trailing = Arrays.copyOf(first, first.length + 1);
        expectFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalBundle.select(trailing, target(
                    "1.7.10", "forge", "client", "forge-srg:1.7.10", 8));
            }
        }, "trailing compressed data");
        final byte[] truncated = Arrays.copyOf(first, first.length - 1);
        expectAnyFailure(new CheckedRunnable() {
            @Override
            public void run() throws Exception {
                UniversalBundle.select(truncated, target(
                    "1.7.10", "forge", "client", "forge-srg:1.7.10", 8));
            }
        });
        System.out.println("Universal bundle fixture passed: bytes=" + first.length);
    }

    @SuppressWarnings("unchecked")
    private static void verifySharedLayers(byte[] bundle) throws Exception {
        Method expand = UniversalBundle.class.getDeclaredMethod("expand", byte[].class);
        expand.setAccessible(true);
        Method unzip = UniversalBundle.class.getDeclaredMethod("unzip", byte[].class);
        unzip.setAccessible(true);
        byte[] expanded = (byte[]) expand.invoke(null, new Object[] {bundle});
        Map<String, byte[]> entries = (Map<String, byte[]>) unzip.invoke(null, new Object[] {expanded});
        Map<String, Object> manifest = Json.decodeObject(new String(
            entries.get(UniversalBundle.MANIFEST), StandardCharsets.UTF_8));
        List<Object> layers = (List<Object>) manifest.get("layers");
        check(layers.size() == 3,
            "two target-specific class layers plus one shared resource layer");
        int objects = 0;
        for (String path : entries.keySet()) if (path.startsWith("objects/")) objects++;
        check(objects == 3, "shared resource is stored as one content object");
    }

    private static UniversalBundle.Variant variant(
        String version,
        String loader,
        String side,
        String namespace,
        int javaFeature,
        String className,
        String result,
        boolean mixin) {
        return variant(version, loader, side, namespace, javaFeature, className, result, mixin, null);
    }

    private static UniversalBundle.Variant variant(
        String version,
        String loader,
        String side,
        String namespace,
        int javaFeature,
        String className,
        String result,
        boolean mixin,
        String mode) {
        Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
        classes.put(className, makeClass(className, javaFeature, result, mode));
        Map<String, byte[]> resources = new LinkedHashMap<String, byte[]>();
        resources.put("fixture/shared.txt", "shared-resource".getBytes(StandardCharsets.UTF_8));
        Map<String, Object> provenance = new LinkedHashMap<String, Object>();
        provenance.put("mappingPipeline", "fixture");
        return new UniversalBundle.Variant(
            version, loader, side, namespace, javaFeature, className, classes, resources,
            mixin ? new ExecutionRequirements(true, 1) : ExecutionRequirements.NONE, provenance);
    }

    private static byte[] makeClass(String binaryName, int javaFeature, String result, String mode) {
        int major = javaFeature + 44;
        ClassWriter writer = new ClassWriter(0);
        writer.visit(major, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
            binaryName.replace('.', '/'), null, "java/lang/Object", null);
        if (mode != null) {
            AnnotationVisitor declared = writer.visitAnnotation("Ldev/mcrepl/api/ReplMode;", false);
            declared.visit("value", mode);
            declared.visitEnd();
        }
        MethodVisitor constructor = writer.visitMethod(
            Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();
        MethodVisitor run = writer.visitMethod(
            Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()Ljava/lang/String;", null, null);
        run.visitCode();
        run.visitLdcInsn(result);
        run.visitInsn(Opcodes.ARETURN);
        run.visitMaxs(1, 0);
        run.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static Map<String, Object> target(
        String version,
        String loader,
        String side,
        String namespace,
        int javaFeature) {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", version);
        target.put("loader", loader);
        target.put("distributionSide", side);
        target.put("runtimeNamespace", namespace);
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("javaFeature", Integer.valueOf(javaFeature));
        info.put("target", target);
        return info;
    }

    private static void expectFailure(CheckedRunnable action, String text) throws Exception {
        try {
            action.run();
            throw new AssertionError("expected failure containing " + text);
        } catch (IllegalArgumentException expected) {
            check(String.valueOf(expected.getMessage()).contains(text),
                "failure contains " + text + ": " + expected.getMessage());
        }
    }

    private static void expectAnyFailure(CheckedRunnable action) throws Exception {
        try {
            action.run();
            throw new AssertionError("expected corrupt bundle failure");
        } catch (Exception expected) {
            // Any checked/argument/ZIP integrity failure is correct for deliberately corrupt bytes.
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
