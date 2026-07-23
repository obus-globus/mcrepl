package dev.mcrepl.universal;

import java.util.LinkedHashMap;
import java.util.Map;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Proves intentional selector remapping without arbitrary string rewriting. */
public final class MixinSelectorRemapperFixture {
    private MixinSelectorRemapperFixture() {}

    public static void main(String[] arguments) {
        NameMappings mappings = NameMappings.parseMojang(
            "named.Renderer -> a:\n"
                + "    void render(int) -> b\n");
        ClassHierarchy hierarchy = new ClassHierarchy();
        hierarchy.add(renderer());
        NameMappings.View view = mappings.namedToObfuscated(hierarchy);
        byte[] selected = MixinSelectorRemapper.remap(mixin(), view);
        byte[] remapped = view.remap(selected);
        Evidence evidence = new Evidence();
        new ClassReader(remapped).accept(evidence, 0);
        check(evidence.targetClass, "@Mixin class literal remapped structurally");
        check(evidence.methodSelector, "@Inject method selector remapped intentionally");
        check(evidence.handlerDescriptor, "handler descriptor remapped structurally");
        check(evidence.unrelatedString, "unrelated string constant preserved");
        Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
        classes.put("example.Hook", remapped);
        ExecutionRequirements requirements = ExecutionRequirements.fromClasses(classes);
        check(requirements.instrumentation
                && requirements.mixinApi == ExecutionRequirements.MIXIN_API_VERSION
                && requirements.managedLifecycle == ExecutionRequirements.MANAGED_LIFECYCLE_VERSION,
            "Mixin annotation infers exact execution requirements");
        Map<String, byte[]> cleanupClasses = new LinkedHashMap<String, byte[]>();
        cleanupClasses.put("example.Cleanup", cleanup());
        ExecutionRequirements cleanupRequirements =
            ExecutionRequirements.fromClasses(cleanupClasses);
        check(!cleanupRequirements.instrumentation
                && cleanupRequirements.mixinApi == 0
                && cleanupRequirements.managedLifecycle
                    == ExecutionRequirements.MANAGED_LIFECYCLE_VERSION,
            "optional uninstall infers managed lifecycle without Instrumentation");
        System.out.println("Mixin selector remapper fixture passed");
    }

    private static byte[] renderer() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "named/Renderer", null, "java/lang/Object", null);
        MethodVisitor render = writer.visitMethod(Opcodes.ACC_PUBLIC, "render", "(I)V", null, null);
        render.visitCode();
        render.visitInsn(Opcodes.RETURN);
        render.visitMaxs(0, 2);
        render.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] mixin() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "example/Hook", null, "java/lang/Object", null);
        AnnotationVisitor mixin = writer.visitAnnotation("Ldev/mcrepl/api/mixin/Mixin;", true);
        mixin.visit("value", Type.getObjectType("named/Renderer"));
        mixin.visitEnd();
        MethodVisitor handler = writer.visitMethod(
            Opcodes.ACC_STATIC, "after", "(Lnamed/Renderer;I)V", null, null);
        AnnotationVisitor inject = handler.visitAnnotation("Ldev/mcrepl/api/mixin/Inject;", true);
        inject.visit("method", "render");
        AnnotationVisitor at = inject.visitAnnotation("at", "Ldev/mcrepl/api/mixin/At;");
        at.visit("value", "TAIL");
        at.visitEnd();
        inject.visitEnd();
        handler.visitCode();
        handler.visitLdcInsn("render");
        handler.visitInsn(Opcodes.POP);
        handler.visitInsn(Opcodes.RETURN);
        handler.visitMaxs(1, 2);
        handler.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] cleanup() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "example/Cleanup", null,
            "java/lang/Object", null);
        MethodVisitor uninstall = writer.visitMethod(
            Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
            "uninstall",
            "(Ljava/util/Map;)Ljava/lang/Object;",
            null,
            null);
        uninstall.visitCode();
        uninstall.visitInsn(Opcodes.ACONST_NULL);
        uninstall.visitInsn(Opcodes.ARETURN);
        uninstall.visitMaxs(1, 1);
        uninstall.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }

    private static final class Evidence extends ClassVisitor {
        boolean targetClass;
        boolean methodSelector;
        boolean handlerDescriptor;
        boolean unrelatedString;

        Evidence() {
            super(Opcodes.ASM9);
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (!"Ldev/mcrepl/api/mixin/Mixin;".equals(descriptor)) return null;
            return new AnnotationVisitor(Opcodes.ASM9) {
                @Override
                public void visit(String name, Object value) {
                    if ("value".equals(name) && Type.getObjectType("a").equals(value)) targetClass = true;
                }
            };
        }

        @Override
        public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
            if (!"after".equals(name)) return null;
            if ("(La;I)V".equals(descriptor)) handlerDescriptor = true;
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                    if (!"Ldev/mcrepl/api/mixin/Inject;".equals(descriptor)) return null;
                    return new AnnotationVisitor(Opcodes.ASM9) {
                        @Override
                        public void visit(String name, Object value) {
                            if ("method".equals(name) && "b".equals(value)) methodSelector = true;
                        }
                    };
                }

                @Override
                public void visitLdcInsn(Object value) {
                    if ("render".equals(value)) unrelatedString = true;
                }
            };
        }
    }
}
