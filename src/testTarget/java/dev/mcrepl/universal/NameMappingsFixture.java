package dev.mcrepl.universal;

import java.util.LinkedHashMap;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Synthetic proof of descriptors, inverse class mapping, and inherited member resolution. */
public final class NameMappingsFixture {
    private NameMappingsFixture() {}

    public static void main(String[] arguments) {
        String text = "named.Base -> a:\n"
            + "    int count -> b\n"
            + "    java.lang.String label() -> c\n"
            + "named.Child -> d:\n"
            + "    void touch() -> e\n"
            + "named.Mode -> m:\n"
            + "    named.Mode FAST -> a\n"
            + "named.Marker -> n:\n"
            + "    named.Mode value() -> b\n"
            + "named.Function -> f:\n"
            + "    java.lang.String apply(java.lang.String) -> g\n"
            + "    int apply(int) -> h\n";
        NameMappings mappings = NameMappings.parseMojang(text);
        check(mappings.classCount() == 5, "class count");
        check(mappings.fieldCount() == 2, "field count");
        check(mappings.methodCount() == 5, "method count");

        byte[] base = base();
        byte[] child = child();
        ClassHierarchy hierarchy = new ClassHierarchy();
        hierarchy.add(base);
        hierarchy.add(child);
        byte[] mapped = mappings.namedToObfuscated(hierarchy).remap(child);
        Evidence evidence = new Evidence();
        new ClassReader(mapped).accept(evidence, 0);
        check("d".equals(evidence.className), "child class maps to d");
        check("a".equals(evidence.superName), "base class maps to a");
        check(evidence.fieldReference, "inherited field reference maps to a/d.b:I");
        check(evidence.methodReference, "inherited method reference maps to a/d.c()Ljava/lang/String;");
        check(evidence.declaredMethod, "declared method touch maps to e");
        check(evidence.annotationEnum, "annotation attribute, enum descriptor, and enum constant map");
        check(evidence.invokeDynamic, "overloaded LambdaMetafactory SAM maps by exact descriptor");

        Handle metafactory = new Handle(
            Opcodes.H_INVOKESTATIC,
            "java/lang/invoke/LambdaMetafactory",
            "metafactory",
            "()V",
            false);
        String indy = mappings.namedToObfuscated(hierarchy).mapInvokeDynamicMethodName(
            "apply",
            "()Lnamed/Function;",
            metafactory,
            org.objectweb.asm.Type.getMethodType("(Ljava/lang/String;)Ljava/lang/String;"));
        check("g".equals(indy), "overloaded LambdaMetafactory SAM maps by exact descriptor");

        ClassHierarchy inverseHierarchy = new ClassHierarchy();
        inverseHierarchy.add(mapped);
        byte[] restored = mappings.obfuscatedToNamed(inverseHierarchy).remap(mapped);
        check("named/Child".equals(new ClassReader(restored).getClassName()), "inverse class mapping");

        NameMappings intermediary = NameMappings.parseTinyV1(
            "v1\tofficial\tintermediary\n"
                + "CLASS\ta\tnet/minecraft/class_1\n"
                + "CLASS\td\tnet/minecraft/class_2\n"
                + "FIELD\ta\tI\tb\tfield_1\n"
                + "METHOD\ta\t()Ljava/lang/String;\tc\tmethod_1\n"
                + "METHOD\td\t()V\te\tmethod_2\n"
                + "# INTERMEDIARY-COUNTER method 3\n");
        check(intermediary.classCount() == 2, "Tiny class count");
        check(intermediary.fieldCount() == 1, "Tiny field count");
        check(intermediary.methodCount() == 2, "Tiny method count");
        NameMappings.View intermediaryView = intermediary.namedToObfuscated(inverseHierarchy);
        check("net/minecraft/class_2".equals(intermediaryView.map("d")), "Tiny class mapping");
        check("field_1".equals(intermediaryView.mapFieldName("d", "b", "I")),
            "Tiny inherited field mapping");
        check("method_1".equals(intermediaryView.mapMethodName(
            "d", "c", "()Ljava/lang/String;")), "Tiny inherited method mapping");

        NameMappings yarn = NameMappings.parseTinyV2(
            "tiny\t2\t0\tintermediary\tnamed\n"
                + "c\tnet/minecraft/class_1\tnet/minecraft/FriendlyBase\n"
                + "\tf\tI\tfield_1\tcount\n"
                + "\tm\t()Ljava/lang/String;\tmethod_1\tlabel\n"
                + "\t\tp\t0\t\tignoredParameter\n"
                + "c\tnet/minecraft/class_2\tnet/minecraft/FriendlyChild\n"
                + "\tm\t()V\tmethod_2\ttouch\n",
            "intermediary", "named");
        check(yarn.classCount() == 2, "Tiny v2 class count");
        check(yarn.fieldCount() == 1, "Tiny v2 field count");
        check(yarn.methodCount() == 2, "Tiny v2 method count");
        NameMappings namedToIntermediary = yarn.inverted();
        check("net/minecraft/class_2".equals(namedToIntermediary
            .namedToObfuscated(null).map("net/minecraft/FriendlyChild")), "Tiny v2 inverse class");
        check("method_2".equals(namedToIntermediary.namedToObfuscated(null).mapMethodName(
            "net/minecraft/FriendlyChild", "touch", "()V")), "Tiny v2 inverse method");

        NameMappings srg = NameMappings.parseSrg(
            "PK: . net/minecraft/src\n"
                + "CL: a net/minecraft/Example\n"
                + "FD: a/b net/minecraft/Example/field_1\n"
                + "MD: a/c (D)I net/minecraft/Example/func_1 (D)I\n");
        check("net/minecraft/Example".equals(
            srg.namedToObfuscated(null).map("a")), "SRG class");
        check("field_1".equals(srg.namedToObfuscated(null).mapFieldName("a", "b", "I")),
            "descriptorless SRG field");
        check("func_1".equals(srg.namedToObfuscated(null).mapMethodName("a", "c", "(D)I")),
            "SRG method");
        Map<String, String> mcpMethods = new LinkedHashMap<String, String>();
        mcpMethods.put("func_1", "floor_double");
        Map<String, String> mcpFields = new LinkedHashMap<String, String>();
        mcpFields.put("field_1", "count");
        NameMappings mcp = srg.targetRenameOverlay(mcpMethods, mcpFields);
        check("floor_double".equals(mcp.namedToObfuscated(null).mapMethodName(
            "net/minecraft/Example", "func_1", "(D)I")), "SRG to MCP method");
        check("func_1".equals(mcp.inverted().namedToObfuscated(null).mapMethodName(
            "net/minecraft/Example", "floor_double", "(D)I")), "MCP to SRG method");
        check("field_1".equals(mcp.inverted().namedToObfuscated(null).mapFieldName(
            "net/minecraft/Example", "count", "I")), "MCP to descriptorless SRG field");
        NameMappings tsrg = NameMappings.parseTsrg(
            "a net/minecraft/Example\n"
                + "\tb field_1\n"
                + "\tc (La;)I func_1\n");
        check("net/minecraft/Example".equals(
            tsrg.namedToObfuscated(null).map("a")), "TSRG class");
        check("field_1".equals(tsrg.namedToObfuscated(null).mapFieldName("a", "b", "I")),
            "descriptorless TSRG field");
        check("func_1".equals(tsrg.namedToObfuscated(null).mapMethodName("a", "c", "(La;)I")),
            "TSRG method");
        check("c".equals(tsrg.inverted().namedToObfuscated(null).mapMethodName(
            "net/minecraft/Example", "func_1", "(Lnet/minecraft/Example;)I")),
            "TSRG inverse descriptor");
        NameMappings ambiguousTsrg = NameMappings.parseTsrg(
            "a net/minecraft/Example\n"
                + "\ta (La;)V func_ambiguous\n"
                + "\tb (La;)V func_ambiguous\n");
        check("func_ambiguous".equals(ambiguousTsrg.namedToObfuscated(null).mapMethodName(
            "a", "a", "(La;)V")), "non-bijective TSRG first forward method");
        check("func_ambiguous".equals(ambiguousTsrg.namedToObfuscated(null).mapMethodName(
            "a", "b", "(La;)V")), "non-bijective TSRG second forward method");
        check("func_ambiguous".equals(ambiguousTsrg.inverted().namedToObfuscated(null)
            .mapMethodName(
                "net/minecraft/Example",
                "func_ambiguous",
                "(Lnet/minecraft/Example;)V")),
            "ambiguous TSRG inverse preserves the submitted name");
        Map<String, String> officialClasses = new LinkedHashMap<String, String>();
        officialClasses.put("a", "net/minecraft/Example");
        NameMappings tsrg2 = NameMappings.parseTsrg2(
            "tsrg2 obf srg id\n"
                + "a net/minecraft/src/C_1_ 1\n"
                + "\tb f_1_ 2\n"
                + "\tc (La;)I m_1_ 3\n"
                + "\t\t0 o p_1_ 4\n",
            officialClasses);
        check("net/minecraft/Example".equals(
            tsrg2.namedToObfuscated(null).map("a")), "TSRG2 overridden class");
        check("m_1_".equals(tsrg2.namedToObfuscated(null).mapMethodName("a", "c", "(La;)I")),
            "TSRG2 method");
        check("c".equals(tsrg2.inverted().namedToObfuscated(null).mapMethodName(
            "net/minecraft/Example", "m_1_", "(Lnet/minecraft/Example;)I")),
            "TSRG2 inverse descriptor");

        NameMappings diamondMappings = NameMappings.parseTinyV1(
            "v1\tofficial\tintermediary\n"
                + "CLASS\tleft\tleft\n"
                + "CLASS\tright\tright\n"
                + "CLASS\tdiamond\tdiamond\n"
                + "METHOD\tleft\t()V\te\tleftName\n"
                + "METHOD\tright\t()V\te\trightName\n");
        ClassHierarchy diamondHierarchy = new ClassHierarchy();
        diamondHierarchy.add(interfaceType("left"));
        diamondHierarchy.add(interfaceType("right"));
        diamondHierarchy.add(diamond());
        check("e".equals(diamondMappings.namedToObfuscated(diamondHierarchy)
                .mapMethodName("diamond", "e", "()V")),
            "ambiguous inherited interface mappings preserve the declaration name");
        System.out.println("name mappings fixture passed");
    }

    private static byte[] base() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "named/Base", null, "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_PUBLIC, "count", "I", null, null).visitEnd();
        MethodVisitor label = writer.visitMethod(
            Opcodes.ACC_PUBLIC, "label", "()Ljava/lang/String;", null, null);
        label.visitCode();
        label.visitLdcInsn("label");
        label.visitInsn(Opcodes.ARETURN);
        label.visitMaxs(1, 1);
        label.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] child() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "named/Child", null, "named/Base", null);
        AnnotationVisitor marker = writer.visitAnnotation("Lnamed/Marker;", true);
        marker.visitEnum("value", "Lnamed/Mode;", "FAST");
        marker.visitEnd();
        MethodVisitor touch = writer.visitMethod(Opcodes.ACC_PUBLIC, "touch", "()V", null, null);
        touch.visitCode();
        touch.visitVarInsn(Opcodes.ALOAD, 0);
        touch.visitInsn(Opcodes.DUP);
        touch.visitFieldInsn(Opcodes.GETFIELD, "named/Child", "count", "I");
        touch.visitInsn(Opcodes.POP);
        touch.visitMethodInsn(
            Opcodes.INVOKEVIRTUAL,
            "named/Child",
            "label",
            "()Ljava/lang/String;",
            false);
        touch.visitInsn(Opcodes.POP);
        Handle metafactory = new Handle(
            Opcodes.H_INVOKESTATIC,
            "java/lang/invoke/LambdaMetafactory",
            "metafactory",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;"
                + "Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
            false);
        org.objectweb.asm.Type sam = org.objectweb.asm.Type.getMethodType(
            "(Ljava/lang/String;)Ljava/lang/String;");
        touch.visitInvokeDynamicInsn(
            "apply",
            "()Lnamed/Function;",
            metafactory,
            sam,
            new Handle(
                Opcodes.H_INVOKESTATIC,
                "named/Child",
                "lambda",
                "(Ljava/lang/String;)Ljava/lang/String;",
                false),
            sam);
        touch.visitInsn(Opcodes.POP);
        touch.visitInsn(Opcodes.RETURN);
        touch.visitMaxs(2, 1);
        touch.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] interfaceType(String name) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8,
            Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
            name, null, "java/lang/Object", null);
        writer.visitMethod(
            Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "e", "()V", null, null).visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] diamond() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "diamond", null,
            "java/lang/Object", new String[] {"left", "right"});
        writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "e", "()V", null, null)
            .visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }

    private static final class Evidence extends ClassVisitor {
        String className;
        String superName;
        boolean fieldReference;
        boolean methodReference;
        boolean declaredMethod;
        boolean annotationEnum;
        boolean invokeDynamic;

        Evidence() {
            super(Opcodes.ASM9);
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (!"Ln;".equals(descriptor)) return null;
            return new AnnotationVisitor(Opcodes.ASM9) {
                @Override
                public void visitEnum(String name, String descriptor, String value) {
                    if ("b".equals(name) && "Lm;".equals(descriptor) && "a".equals(value)) {
                        annotationEnum = true;
                    }
                }
            };
        }

        @Override
        public void visit(
            int version,
            int access,
            String name,
            String signature,
            String superName,
            String[] interfaces) {
            className = name;
            this.superName = superName;
        }

        @Override
        public MethodVisitor visitMethod(
            int access,
            String name,
            String descriptor,
            String signature,
            String[] exceptions) {
            if ("e".equals(name) && "()V".equals(descriptor)) declaredMethod = true;
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
                    if ("d".equals(owner) && "b".equals(name) && "I".equals(descriptor)) {
                        fieldReference = true;
                    }
                }

                @Override
                public void visitMethodInsn(
                    int opcode,
                    String owner,
                    String name,
                    String descriptor,
                    boolean isInterface) {
                    if ("d".equals(owner) && "c".equals(name)
                        && "()Ljava/lang/String;".equals(descriptor)) methodReference = true;
                }

                @Override
                public void visitInvokeDynamicInsn(
                    String name,
                    String descriptor,
                    Handle bootstrapMethodHandle,
                    Object... bootstrapMethodArguments) {
                    if ("g".equals(name) && "()Lf;".equals(descriptor)) invokeDynamic = true;
                }
            };
        }
    }
}
