package dev.mcrepl.universal;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** A small, evidence-selected method-body-only transformation. */
final class HookPlan {
    static final String BRIDGE_OWNER = "dev/mcrepl/universal/hook/HookBridge";
    static final String BRIDGE_DESCRIPTOR = "()V";

    final String id;
    final String targetClassName;
    final String targetInternalName;
    final String methodName;
    final String methodDescriptor;
    final String bridgeMethod;

    HookPlan(String id, String targetClassName, String methodName, String methodDescriptor) {
        this(id, targetClassName, methodName, methodDescriptor, "drainServer");
    }

    HookPlan(String id, String targetClassName, String methodName, String methodDescriptor, String bridgeMethod) {
        this.id = id;
        this.targetClassName = targetClassName;
        this.targetInternalName = targetClassName.replace('.', '/');
        this.methodName = methodName;
        this.methodDescriptor = methodDescriptor;
        this.bridgeMethod = bridgeMethod;
    }

    static List<HookPlan> serverPlans() {
        return Collections.unmodifiableList(Arrays.asList(
            new HookPlan(
                "server-mojmap-tickServer-booleansupplier-v1",
                "net.minecraft.server.MinecraftServer",
                "tickServer",
                "(Ljava/util/function/BooleanSupplier;)V"),
            new HookPlan(
                "server-fabric-intermediary-method_3813-booleansupplier-v1",
                "net.minecraft.server.MinecraftServer",
                "method_3813",
                "(Ljava/util/function/BooleanSupplier;)V"),
            new HookPlan(
                "server-forge-official-srg-m_5703_-booleansupplier-v1",
                "net.minecraft.server.MinecraftServer",
                "m_5703_",
                "(Ljava/util/function/BooleanSupplier;)V"),
            new HookPlan(
                "server-forge-srg-func_71217_p-booleansupplier-v1",
                "net.minecraft.server.MinecraftServer",
                "func_71217_p",
                "(Ljava/util/function/BooleanSupplier;)V"),
            new HookPlan(
                "server-forge-srg-func_71217_p-noargs-v1",
                "net.minecraft.server.MinecraftServer",
                "func_71217_p",
                "()V")));
    }

    static List<HookPlan> clientPlans() {
        return Collections.unmodifiableList(Arrays.asList(
            new HookPlan(
                "client-mojmap-tick-v1",
                "net.minecraft.client.Minecraft",
                "tick",
                "()V",
                "drainClient"),
            new HookPlan(
                "client-fabric-intermediary-method_1574-v1",
                "net.minecraft.client.Minecraft",
                "method_1574",
                "()V",
                "drainClient"),
            new HookPlan(
                "client-forge-official-srg-m_91398_-v1",
                "net.minecraft.client.Minecraft",
                "m_91398_",
                "()V",
                "drainClient"),
            new HookPlan(
                "client-forge-srg-func_71407_l-v1",
                "net.minecraft.client.Minecraft",
                "func_71407_l",
                "()V",
                "drainClient")));
    }

    boolean matches(byte[] baseline) {
        ClassReader reader = new ClassReader(baseline);
        if (!targetInternalName.equals(reader.getClassName())) return false;

        final int[] targetMethods = new int[1];
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                if (methodName.equals(name) && methodDescriptor.equals(descriptor)) targetMethods[0]++;
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return targetMethods[0] == 1;
    }

    byte[] prepare(byte[] baseline) {
        final int[] targetMethods = new int[1];
        ClassReader reader = new ClassReader(baseline);
        if (!targetInternalName.equals(reader.getClassName())) {
            throw new IllegalArgumentException(
                "hook plan " + id + " expected " + targetInternalName + " but received " + reader.getClassName());
        }

        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                MethodVisitor delegate = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (!methodName.equals(name) || !methodDescriptor.equals(descriptor)) return delegate;
                targetMethods[0]++;
                return new MethodVisitor(Opcodes.ASM9, delegate) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        super.visitMethodInsn(
                            Opcodes.INVOKESTATIC,
                            BRIDGE_OWNER,
                            bridgeMethod,
                            BRIDGE_DESCRIPTOR,
                            false);
                    }
                };
            }
        }, 0);
        if (targetMethods[0] != 1) {
            throw new IllegalStateException(
                "hook plan " + id + " found " + targetMethods[0] + " matching methods; expected exactly one");
        }
        return writer.toByteArray();
    }
}
