package dev.mcrepl.universal;

import java.lang.reflect.Method;
import java.util.Collections;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Proves TAIL arguments survive optimizer-produced TOP locals and recomputed stack-map frames. */
public final class LateMixinFrameFixture {
    private static final String BINARY_NAME = "fixture.OptimizedTailTarget";
    private static final String INTERNAL_NAME = "fixture/OptimizedTailTarget";

    private LateMixinFrameFixture() {}

    public static void main(String[] arguments) throws Exception {
        byte[] original = targetBytes();
        ByteLoader originalLoader = new ByteLoader();
        Class<?> target = originalLoader.define(BINARY_NAME, original);
        Method targetMethod = target.getDeclaredMethod(
            "render", Object.class, Object.class, Double.TYPE);
        Method handler = target.getDeclaredMethod(
            "handler", target, Object.class, Object.class, Double.TYPE);
        Class<?> hookType = Class.forName("dev.mcrepl.universal.LateMixinManager$Hook");
        java.lang.reflect.Constructor<?> hookConstructor = hookType.getDeclaredConstructor(
            Integer.TYPE, Class.class, Class.class, Method.class, Method.class, String.class);
        hookConstructor.setAccessible(true);
        Object hook = hookConstructor.newInstance(
            Integer.valueOf(1234), target, target, targetMethod, handler, "TAIL");
        Method transform = LateMixinManager.class.getDeclaredMethod(
            "transform", byte[].class, java.util.List.class);
        transform.setAccessible(true);
        byte[] transformed = (byte[]) transform.invoke(null, original, Collections.singletonList(hook));

        ByteLoader transformedLoader = new ByteLoader();
        transformedLoader.define("dev.mcrepl.universal.hook.HookBridge", bridgeBytes());
        Class<?> verified = transformedLoader.define(BINARY_NAME, transformed);
        Object instance = verified.getDeclaredConstructor().newInstance();
        verified.getDeclaredMethod("render", Object.class, Object.class, Double.TYPE)
            .invoke(instance, new Object(), new Object(), Double.valueOf(1.0D));
        System.out.println("Late Mixin TAIL frame fixture passed: bytes=" + transformed.length);
    }

    private static byte[] targetBytes() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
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

    private static byte[] bridgeBytes() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
            "dev/mcrepl/universal/hook/HookBridge", null, "java/lang/Object", null);
        MethodVisitor invoke = writer.visitMethod(
            Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
            "invoke",
            "(I[Ljava/lang/Object;)V",
            null,
            null);
        invoke.visitCode();
        invoke.visitInsn(Opcodes.RETURN);
        invoke.visitMaxs(0, 2);
        invoke.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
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
