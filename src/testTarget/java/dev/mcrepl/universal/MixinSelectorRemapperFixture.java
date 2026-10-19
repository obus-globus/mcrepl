package dev.mcrepl.universal;

import java.io.File;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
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

    public static void main(String[] arguments) throws Exception {
        NameMappings mappings = NameMappings.parseMojang(
            "named.Renderer -> a:\n"
                + "    void render(int) -> b\n"
                + "    int value(int) -> c\n"
                + "    int staticOwner(named.Renderer,int) -> d\n"
                + "    void tick(int) -> g\n"
                + "    int count -> f\n"
                + "named.Product -> p:\n");
        ClassHierarchy hierarchy = new ClassHierarchy();
        hierarchy.add(renderer());
        hierarchy.add(product());
        NameMappings.View view = mappings.namedToObfuscated(hierarchy);
        byte[] selected = MixinSelectorRemapper.remap(
            mixin(), view, Collections.<String>emptySet());
        byte[] remapped = view.remap(selected);
        Evidence evidence = new Evidence();
        new ClassReader(remapped).accept(evidence, 0);
        check(evidence.targetClass, "@Mixin class literal remapped structurally");
        check(evidence.methodSelector, "@Inject method selector remapped intentionally");
        check(evidence.replaceSelector, "@Replace method selector remapped intentionally");
        check(evidence.modifyReturnSelector,
            "@ModifyReturn method selector remapped intentionally");
        check(evidence.staticTargetSelector,
            "explicit static target disambiguation participates in selector remapping");
        check(evidence.redirectMethod, "@Redirect enclosing method name remaps");
        check(evidence.redirectDescriptor, "@Redirect enclosing method descriptor remaps");
        check(evidence.redirectOwner, "@Redirect operation owner remaps");
        check(evidence.redirectInvoke, "@Redirect invocation name remaps");
        check(evidence.redirectField,
            "@Redirect exact field selector remaps structurally");
        check(evidence.redirectNewOwner,
            "@Redirect NEW owner and handler result remap structurally");
        check(evidence.handlerDescriptor, "handler descriptor remapped structurally");
        check(evidence.unrelatedString, "unrelated string constant preserved");
        verifyInferredStaticTargets(view);
        Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
        classes.put("example.Hook", remapped);
        ExecutionRequirements requirements = ExecutionRequirements.fromClasses(classes);
        check(requirements.instrumentation
                && requirements.mixinApi == ExecutionRequirements.BASELINE_MIXIN_API_VERSION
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

    private static void verifyInferredStaticTargets(NameMappings.View view) throws Exception {
        File classpath = Files.createTempDirectory("mcrepl-selector-classpath").toFile();
        File named = new File(classpath, "named");
        check(named.mkdirs(), "temporary named package");
        Files.write(new File(named, "Renderer.class").toPath(), renderer());
        Map<String, byte[]> definitions = new LinkedHashMap<String, byte[]>();
        definitions.put("example.StaticHook", staticMixin());
        MixinCompileValidator.Validation validation = MixinCompileValidator.validate(
            definitions, Collections.singletonList(classpath));
        check(validation.mixinApi == 7, "a static @Inject target requires Mixin API 7");
        Set<String> staticHandlers = validation.staticHandlers;
        check(staticHandlers.equals(Collections.singleton(MixinSelectorRemapper.handlerKey(
                "example/StaticHook", "replaceStatic", "(Lnamed/Renderer;I)I"))),
            "compile validation proves the owner-leading handler targets a static method");
        final boolean[] evidence = new boolean[3];
        new ClassReader(view.remap(MixinSelectorRemapper.remap(staticMixin(), view, staticHandlers)))
            .accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(
                    int access, final String name, String descriptor,
                    String signature, String[] exceptions) {
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                            return new AnnotationVisitor(Opcodes.ASM9) {
                                @Override
                                public void visit(String element, Object value) {
                                    if ("replaceStatic".equals(name) && "method".equals(element)
                                        && "d".equals(value)) evidence[0] = true;
                                    if ("replaceStatic".equals(name)
                                        && "staticTarget".equals(element)
                                        && Boolean.TRUE.equals(value)) evidence[1] = true;
                                    if ("tick".equals(name) && "method".equals(element)
                                        && "g".equals(value)) evidence[2] = true;
                                }
                            };
                        }
                    };
                }
            }, 0);
        check(evidence[0], "inferred static @Replace selector remaps by its static descriptor");
        check(evidence[1], "inferred static target is recorded for later stages and the runtime");
        check(evidence[2], "static @Inject selector remaps");
        Files.delete(new File(named, "Renderer.class").toPath());
        Files.delete(named.toPath());
        Files.delete(classpath.toPath());
    }

    private static byte[] staticMixin() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "example/StaticHook", null,
            "java/lang/Object", null);
        AnnotationVisitor mixin = writer.visitAnnotation("Ldev/mcrepl/api/mixin/Mixin;", true);
        mixin.visit("value", Type.getObjectType("named/Renderer"));
        mixin.visitEnd();
        MethodVisitor replacement = writer.visitMethod(
            Opcodes.ACC_STATIC, "replaceStatic", "(Lnamed/Renderer;I)I", null, null);
        AnnotationVisitor replace = replacement.visitAnnotation(
            "Ldev/mcrepl/api/mixin/Replace;", true);
        replace.visit("method", "staticOwner");
        replace.visitEnd();
        replacement.visitCode();
        replacement.visitInsn(Opcodes.ICONST_0);
        replacement.visitInsn(Opcodes.IRETURN);
        replacement.visitMaxs(1, 2);
        replacement.visitEnd();
        MethodVisitor tick = writer.visitMethod(Opcodes.ACC_STATIC, "tick", "(I)V", null, null);
        AnnotationVisitor inject = tick.visitAnnotation("Ldev/mcrepl/api/mixin/Inject;", true);
        inject.visit("method", "tick");
        AnnotationVisitor at = inject.visitAnnotation("at", "Ldev/mcrepl/api/mixin/At;");
        at.visit("value", "HEAD");
        at.visitEnd();
        inject.visitEnd();
        tick.visitCode();
        tick.visitInsn(Opcodes.RETURN);
        tick.visitMaxs(0, 1);
        tick.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] renderer() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "named/Renderer", null, "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_PUBLIC, "count", "I", null, null).visitEnd();
        MethodVisitor render = writer.visitMethod(Opcodes.ACC_PUBLIC, "render", "(I)V", null, null);
        render.visitCode();
        render.visitInsn(Opcodes.RETURN);
        render.visitMaxs(0, 2);
        render.visitEnd();
        MethodVisitor value = writer.visitMethod(Opcodes.ACC_PUBLIC, "value", "(I)I", null, null);
        value.visitCode();
        value.visitVarInsn(Opcodes.ILOAD, 1);
        value.visitInsn(Opcodes.IRETURN);
        value.visitMaxs(1, 2);
        value.visitEnd();
        MethodVisitor staticOwner = writer.visitMethod(
            Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
            "staticOwner", "(Lnamed/Renderer;I)I", null, null);
        staticOwner.visitCode();
        staticOwner.visitVarInsn(Opcodes.ILOAD, 1);
        staticOwner.visitInsn(Opcodes.IRETURN);
        staticOwner.visitMaxs(1, 2);
        staticOwner.visitEnd();
        MethodVisitor tick = writer.visitMethod(
            Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "tick", "(I)V", null, null);
        tick.visitCode();
        tick.visitInsn(Opcodes.RETURN);
        tick.visitMaxs(0, 1);
        tick.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] product() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(
            Opcodes.V1_8, Opcodes.ACC_PUBLIC, "named/Product",
            null, "java/lang/Object", null);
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

        MethodVisitor replacement = writer.visitMethod(
            Opcodes.ACC_STATIC, "replace", "(Lnamed/Renderer;I)I", null, null);
        AnnotationVisitor replace = replacement.visitAnnotation(
            "Ldev/mcrepl/api/mixin/Replace;", true);
        replace.visit("method", "value");
        replace.visitEnd();
        replacement.visitCode();
        replacement.visitInsn(Opcodes.ICONST_0);
        replacement.visitInsn(Opcodes.IRETURN);
        replacement.visitMaxs(1, 2);
        replacement.visitEnd();

        MethodVisitor modifier = writer.visitMethod(
            Opcodes.ACC_STATIC, "modify", "(ILnamed/Renderer;I)I", null, null);
        AnnotationVisitor modify = modifier.visitAnnotation(
            "Ldev/mcrepl/api/mixin/ModifyReturn;", true);
        modify.visit("method", "value");
        modify.visitEnd();
        modifier.visitCode();
        modifier.visitVarInsn(Opcodes.ILOAD, 0);
        modifier.visitInsn(Opcodes.IRETURN);
        modifier.visitMaxs(1, 3);
        modifier.visitEnd();

        MethodVisitor staticReplacement = writer.visitMethod(
            Opcodes.ACC_STATIC, "replaceStatic", "(Lnamed/Renderer;I)I", null, null);
        AnnotationVisitor replaceStatic = staticReplacement.visitAnnotation(
            "Ldev/mcrepl/api/mixin/Replace;", true);
        replaceStatic.visit("method", "staticOwner");
        replaceStatic.visit("staticTarget", Boolean.TRUE);
        replaceStatic.visitEnd();
        staticReplacement.visitCode();
        staticReplacement.visitInsn(Opcodes.ICONST_0);
        staticReplacement.visitInsn(Opcodes.IRETURN);
        staticReplacement.visitMaxs(1, 2);
        staticReplacement.visitEnd();

        MethodVisitor redirectInvocation = writer.visitMethod(
            Opcodes.ACC_STATIC, "redirectInvocation", "(Lnamed/Renderer;I)I", null, null);
        AnnotationVisitor redirect = redirectInvocation.visitAnnotation(
            "Ldev/mcrepl/api/mixin/Redirect;", true);
        redirect.visit("method", "render");
        redirect.visit("descriptor", "(I)V");
        AnnotationVisitor redirectAt = redirect.visitAnnotation(
            "at", "Ldev/mcrepl/api/mixin/At;");
        redirectAt.visit("value", "INVOKE");
        redirectAt.visit("owner", Type.getObjectType("named/Renderer"));
        redirectAt.visit("name", "value");
        redirectAt.visit("ordinal", Integer.valueOf(0));
        redirectAt.visitEnd();
        redirect.visitEnd();
        redirectInvocation.visitCode();
        redirectInvocation.visitInsn(Opcodes.ICONST_0);
        redirectInvocation.visitInsn(Opcodes.IRETURN);
        redirectInvocation.visitMaxs(1, 2);
        redirectInvocation.visitEnd();

        MethodVisitor redirectField = writer.visitMethod(
            Opcodes.ACC_STATIC, "redirectField", "(Lnamed/Renderer;)I", null, null);
        AnnotationVisitor field = redirectField.visitAnnotation(
            "Ldev/mcrepl/api/mixin/Redirect;", true);
        field.visit("method", "render");
        field.visit("descriptor", "(I)V");
        AnnotationVisitor fieldAt = field.visitAnnotation(
            "at", "Ldev/mcrepl/api/mixin/At;");
        fieldAt.visit("value", "FIELD_GET");
        fieldAt.visit("owner", Type.getObjectType("named/Renderer"));
        fieldAt.visit("name", "count");
        fieldAt.visit("all", Boolean.TRUE);
        fieldAt.visitEnd();
        field.visitEnd();
        redirectField.visitCode();
        redirectField.visitInsn(Opcodes.ICONST_0);
        redirectField.visitInsn(Opcodes.IRETURN);
        redirectField.visitMaxs(1, 1);
        redirectField.visitEnd();

        MethodVisitor redirectNew = writer.visitMethod(
            Opcodes.ACC_STATIC, "redirectNew", "(I)Lnamed/Product;", null, null);
        AnnotationVisitor allocation = redirectNew.visitAnnotation(
            "Ldev/mcrepl/api/mixin/Redirect;", true);
        allocation.visit("method", "render");
        allocation.visit("descriptor", "(I)V");
        AnnotationVisitor allocationAt = allocation.visitAnnotation(
            "at", "Ldev/mcrepl/api/mixin/At;");
        allocationAt.visit("value", "NEW");
        allocationAt.visit("owner", Type.getObjectType("named/Product"));
        allocationAt.visit("ordinal", Integer.valueOf(0));
        allocationAt.visitEnd();
        allocation.visitEnd();
        redirectNew.visitCode();
        redirectNew.visitInsn(Opcodes.ACONST_NULL);
        redirectNew.visitInsn(Opcodes.ARETURN);
        redirectNew.visitMaxs(1, 1);
        redirectNew.visitEnd();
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
        boolean replaceSelector;
        boolean modifyReturnSelector;
        boolean staticTargetSelector;
        boolean redirectMethod;
        boolean redirectDescriptor;
        boolean redirectOwner;
        boolean redirectInvoke;
        boolean redirectField;
        boolean redirectNewOwner;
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
            final String visitedMethodDescriptor = descriptor;
            if ("after".equals(name) && "(La;I)V".equals(descriptor)) {
                handlerDescriptor = true;
            }
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                    final String operation = descriptor;
                    if (!"Ldev/mcrepl/api/mixin/Inject;".equals(operation)
                        && !"Ldev/mcrepl/api/mixin/Replace;".equals(operation)
                        && !"Ldev/mcrepl/api/mixin/ModifyReturn;".equals(operation)
                        && !"Ldev/mcrepl/api/mixin/Redirect;".equals(operation)) return null;
                    return new AnnotationVisitor(Opcodes.ASM9) {
                        @Override
                        public void visit(String element, Object value) {
                            if ("Ldev/mcrepl/api/mixin/Redirect;".equals(operation)
                                && "descriptor".equals(element) && "(I)V".equals(value)) {
                                redirectDescriptor = true;
                            }
                            if (!"method".equals(element)) return;
                            if ("Ldev/mcrepl/api/mixin/Inject;".equals(operation)
                                && "b".equals(value)) methodSelector = true;
                            if ("Ldev/mcrepl/api/mixin/Replace;".equals(operation)
                                && "c".equals(value)) replaceSelector = true;
                            if ("Ldev/mcrepl/api/mixin/ModifyReturn;".equals(operation)
                                && "c".equals(value)) modifyReturnSelector = true;
                            if ("Ldev/mcrepl/api/mixin/Replace;".equals(operation)
                                && "replaceStatic".equals(name)
                                && "d".equals(value)) staticTargetSelector = true;
                            if ("Ldev/mcrepl/api/mixin/Redirect;".equals(operation)
                                && "method".equals(element) && "b".equals(value)) {
                                redirectMethod = true;
                            }
                        }

                        @Override
                        public AnnotationVisitor visitAnnotation(
                            String element,
                            String descriptor) {
                            if (!"Ldev/mcrepl/api/mixin/Redirect;".equals(operation)
                                || !"at".equals(element)) return null;
                            return new AnnotationVisitor(Opcodes.ASM9) {
                                @Override
                                public void visit(String element, Object value) {
                                    if ("owner".equals(element)
                                        && Type.getObjectType("a").equals(value)) {
                                        redirectOwner = true;
                                    }
                                    if ("redirectInvocation".equals(name)
                                        && "name".equals(element) && "c".equals(value)) {
                                        redirectInvoke = true;
                                    }
                                    if ("redirectField".equals(name)
                                        && "name".equals(element) && "f".equals(value)) {
                                        redirectField = true;
                                    }
                                    if ("redirectNew".equals(name)
                                        && "owner".equals(element)
                                        && Type.getObjectType("p").equals(value)) {
                                        redirectNewOwner =
                                            "(I)Lp;".equals(visitedMethodDescriptor);
                                    }
                                }
                            };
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
