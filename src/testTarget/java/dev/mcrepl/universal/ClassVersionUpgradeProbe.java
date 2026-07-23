package dev.mcrepl.universal;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Real-JVMTI proof that Java 8 accepts a loaded Java 6 class retransformed to typed indy bytecode. */
public final class ClassVersionUpgradeProbe {
    private static final String BINARY_NAME = "fixture.VersionUpgradeTarget";
    private static final String INTERNAL_NAME = "fixture/VersionUpgradeTarget";
    private static volatile Instrumentation instrumentation;

    private ClassVersionUpgradeProbe() {}

    public static void premain(String arguments, Instrumentation supplied) {
        instrumentation = supplied;
    }

    static Instrumentation instrumentation() {
        return instrumentation;
    }

    public static void main(String[] arguments) throws Exception {
        Instrumentation active = instrumentation;
        check(active != null, "probe was not started as a Java agent");
        check(active.isRetransformClassesSupported(), "JVM does not support retransformation");

        ByteLoader loader = new ByteLoader();
        final Class<?> target = loader.define(BINARY_NAME, targetBytes(Opcodes.V1_6, false));
        check(active.isModifiableClass(target), "generated Java 6 target is not modifiable");
        final byte[] upgraded = targetBytes(Opcodes.V1_7, true);
        final boolean[] observed = new boolean[1];
        ClassFileTransformer transformer = new ClassFileTransformer() {
            @Override
            public byte[] transform(
                ClassLoader classLoader,
                String className,
                Class<?> classBeingRedefined,
                ProtectionDomain protectionDomain,
                byte[] classfileBuffer) {
                if (classBeingRedefined != target) return null;
                observed[0] = true;
                check(classMajor(classfileBuffer) == Opcodes.V1_6,
                    "HotSpot did not present the original Java 6 class version");
                return upgraded;
            }
        };

        Object instance = target.getDeclaredConstructor().newInstance();
        Method apply = target.getMethod("apply", Integer.TYPE);
        check(((Integer) apply.invoke(instance, Integer.valueOf(21))).intValue() == 22,
            "baseline target behavior");
        active.addTransformer(transformer, true);
        try {
            active.retransformClasses(target);
            check(observed[0], "transformer did not observe the generated target");
            check(((Integer) apply.invoke(instance, Integer.valueOf(21))).intValue() == 42,
                "upgraded invokedynamic behavior");
        } finally {
            active.removeTransformer(transformer);
            active.retransformClasses(target);
        }
        check(((Integer) apply.invoke(instance, Integer.valueOf(21))).intValue() == 22,
            "removing the transformer restored baseline behavior");
        System.out.println("Java 8 class-version retransformation probe passed: 50 -> 51 -> 50");
    }

    public static CallSite bootstrap(
        MethodHandles.Lookup lookup,
        String name,
        MethodType type) throws NoSuchMethodException, IllegalAccessException {
        return new ConstantCallSite(MethodHandles.lookup().findStatic(
            ClassVersionUpgradeProbe.class, "twice", type));
    }

    public static int twice(int value) {
        return value * 2;
    }

    private static byte[] targetBytes(int version, boolean dynamic) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(version, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
            INTERNAL_NAME, null, "java/lang/Object", null);
        MethodVisitor constructor = writer.visitMethod(
            Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(
            Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();

        MethodVisitor apply = writer.visitMethod(
            Opcodes.ACC_PUBLIC, "apply", "(I)I", null, null);
        apply.visitCode();
        apply.visitVarInsn(Opcodes.ILOAD, 1);
        if (dynamic) {
            Handle bootstrap = new Handle(
                Opcodes.H_INVOKESTATIC,
                "dev/mcrepl/universal/ClassVersionUpgradeProbe",
                "bootstrap",
                "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;"
                    + "Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
                false);
            apply.visitInvokeDynamicInsn("apply", "(I)I", bootstrap);
        } else {
            apply.visitInsn(Opcodes.ICONST_1);
            apply.visitInsn(Opcodes.IADD);
        }
        apply.visitInsn(Opcodes.IRETURN);
        apply.visitMaxs(dynamic ? 1 : 2, 2);
        apply.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static int classMajor(byte[] bytes) {
        return ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class ByteLoader extends ClassLoader {
        ByteLoader() {
            super(ClassVersionUpgradeProbe.class.getClassLoader());
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
