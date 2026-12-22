package dev.mcrepl.universal;

import java.lang.reflect.Method;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.Collections;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Proves TAIL arguments survive optimizer-produced TOP locals and recomputed stack-map frames, and
 * that version promotion recomputes frames for unhooked methods too.
 */
public final class LateMixinFrameFixture {
    private static final String BINARY_NAME = "fixture.OptimizedTailTarget";
    private static final String INTERNAL_NAME = "fixture/OptimizedTailTarget";
    private static int dispatchCount;
    private static double dispatchedValue;

    private LateMixinFrameFixture() {}

    public static void main(String[] arguments) throws Throwable {
        byte[] original = targetBytes();
        ByteLoader originalLoader = new ByteLoader();
        Class<?> target = originalLoader.define(BINARY_NAME, original);
        Method targetMethod = target.getDeclaredMethod(
            "render", Object.class, Object.class, Double.TYPE);
        Method handler = target.getDeclaredMethod(
            "handler", target, Object.class, Object.class, Double.TYPE);
        Class<?> hookType = Class.forName("dev.mcrepl.universal.LateMixinManager$Hook");
        java.lang.reflect.Constructor<?> hookConstructor = hookType.getDeclaredConstructor(
            Integer.TYPE, Class.class, Class.class, Method.class, Method.class, String.class, String.class);
        hookConstructor.setAccessible(true);
        Object hook = hookConstructor.newInstance(
            Integer.valueOf(1234), target, target, targetMethod, handler, "INJECT", "TAIL");
        Method transform = LateMixinManager.class.getDeclaredMethod(
            "transform", byte[].class, java.util.List.class);
        transform.setAccessible(true);
        byte[] transformed = (byte[]) transform.invoke(null, original, Collections.singletonList(hook));

        check(classMajor(original) == Opcodes.V1_6, "fixture starts as Java 6 bytecode");
        check(classMajor(transformed) == Opcodes.V1_7,
            "typed hook promotes old bytecode to the minimum invokedynamic version");
        verifyTypedCallSite(transformed);

        ByteLoader transformedLoader = new ByteLoader();
        Class<?> verified = transformedLoader.define(BINARY_NAME, transformed);
        Object instance = verified.getDeclaredConstructor().newInstance();
        verified.getDeclaredMethod("render", Object.class, Object.class, Double.TYPE)
            .invoke(instance, new Object(), new Object(), Double.valueOf(1.0D));
        check(((Integer) verified.getDeclaredMethod("untouched", Integer.TYPE)
            .invoke(instance, Integer.valueOf(-4))).intValue() == 4,
            "an unhooked frame-less Java 6 method still verifies after promotion");
        verifyDispatcherLink();
        verifyNestSchema(original);
        System.out.println("Late Mixin typed TAIL/frame/version fixture passed: bytes="
            + transformed.length);
    }

    private static byte[] targetBytes() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_6, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
            INTERNAL_NAME, null, "java/lang/Object", null);

        MethodVisitor constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(
            Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();

        String targetDescriptor = "(Ljava/lang/Object;Ljava/lang/Object;D)V";
        MethodVisitor render = writer.visitMethod(
            Opcodes.ACC_PUBLIC, "render", targetDescriptor, null, null);
        Label retainedOnly = new Label();
        render.visitCode();
        render.visitVarInsn(Opcodes.ALOAD, 1);
        render.visitJumpInsn(Opcodes.IFNONNULL, retainedOnly);
        render.visitVarInsn(Opcodes.ALOAD, 2);
        render.visitInsn(Opcodes.POP);
        render.visitLabel(retainedOnly);
        render.visitFrame(Opcodes.F_FULL, 4,
            new Object[] {INTERNAL_NAME, "java/lang/Object", Opcodes.TOP, Opcodes.DOUBLE},
            0, new Object[0]);
        render.visitVarInsn(Opcodes.ALOAD, 1);
        render.visitInsn(Opcodes.POP);
        render.visitInsn(Opcodes.RETURN);
        render.visitMaxs(1, 5);
        render.visitEnd();

        // Java 6 classes may omit or carry stale stack-map frames because HotSpot fails over to
        // the inference verifier below major 51, as load-time ASM transformers commonly rely on.
        MethodVisitor untouched = writer.visitMethod(
            Opcodes.ACC_PUBLIC, "untouched", "(I)I", null, null);
        Label positive = new Label();
        untouched.visitCode();
        untouched.visitVarInsn(Opcodes.ILOAD, 1);
        untouched.visitJumpInsn(Opcodes.IFGE, positive);
        untouched.visitVarInsn(Opcodes.ILOAD, 1);
        untouched.visitInsn(Opcodes.INEG);
        untouched.visitInsn(Opcodes.IRETURN);
        untouched.visitLabel(positive);
        untouched.visitVarInsn(Opcodes.ILOAD, 1);
        untouched.visitInsn(Opcodes.IRETURN);
        untouched.visitMaxs(1, 2);
        untouched.visitEnd();

        MethodVisitor handler = writer.visitMethod(
            Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
            "handler",
            "(L" + INTERNAL_NAME + ";Ljava/lang/Object;Ljava/lang/Object;D)V",
            null,
            null);
        handler.visitCode();
        handler.visitInsn(Opcodes.RETURN);
        handler.visitMaxs(0, 6);
        handler.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void verifyNestSchema(byte[] original) {
        ClassReader reader = new ClassReader(original);
        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public void visit(
                int version, int access, String name, String signature,
                String superName, String[] interfaces) {
                super.visit(version, access, name, signature, superName, interfaces);
                super.visitNestHost("fixture/Host");
            }
        }, 0);
        try {
            StructuralVerifier.verifyMethodBodyOnly(original, writer.toByteArray());
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("schema verification accepted a changed nest host");
    }

    private static void verifyTypedCallSite(byte[] bytes) {
        final int[] dynamicCalls = new int[1];
        final int[] arrays = new int[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access, String name, String descriptor, String signature, String[] exceptions) {
                if (!"render".equals(name)) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitInvokeDynamicInsn(
                        String callName, String callDescriptor, Handle bootstrap, Object... arguments) {
                        check("mcrepl$hook".equals(callName), "typed hook call-site name");
                        check(("(L" + INTERNAL_NAME
                            + ";Ljava/lang/Object;Ljava/lang/Object;D)V").equals(callDescriptor),
                            "typed hook descriptor retains receiver and primitive argument");
                        check(BootstrapBridge.BRIDGE_OWNER.equals(bootstrap.getOwner()),
                            "typed hook uses bootstrap-visible linker");
                        dynamicCalls[0]++;
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        if (opcode == Opcodes.ANEWARRAY) arrays[0]++;
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        check(dynamicCalls[0] == 1, "one typed TAIL call site was emitted");
        check(arrays[0] == 0, "typed TAIL capture allocates no argument array");
    }

    private static void verifyDispatcherLink() throws Throwable {
        LateMixinDispatcher dispatcher = new LateMixinDispatcher();
        Method handler = LateMixinFrameFixture.class.getDeclaredMethod(
            "record", Object.class, Object.class, Double.TYPE);
        handler.setAccessible(true);
        dispatcher.register(
            4321, "fixture", handler, LateMixinDispatcher.FailureMode.SWALLOW);
        MethodType type = MethodType.methodType(
            Void.TYPE, Object.class, Object.class, Double.TYPE);
        CallSite site = dispatcher.link(4321, type);
        MethodHandle invoker = site.dynamicInvoker();
        invoker.invokeExact((Object) "left", (Object) "right", 42.5D);
        check(dispatchCount == 1 && dispatchedValue == 42.5D,
            "constant call site invokes the exact typed handler");
        check(site.getTarget().type().equals(type), "constant call site preserves exact type");
        dispatcher.close();
    }

    private static void record(Object left, Object right, double value) {
        if (!"left".equals(left) || !"right".equals(right)) {
            throw new AssertionError("typed dispatch corrupted reference arguments");
        }
        dispatchCount++;
        dispatchedValue = value;
    }

    private static int classMajor(byte[] bytes) {
        return ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class ByteLoader extends ClassLoader {
        ByteLoader() {
            super(LateMixinFrameFixture.class.getClassLoader());
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
