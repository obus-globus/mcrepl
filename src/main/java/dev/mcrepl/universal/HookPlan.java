package dev.mcrepl.universal;

import java.util.ArrayList;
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
    final String requiredCallerName;
    final String requiredCallerDescriptor;
    final int requiredCallCount;
    final String requiredTargetCallName;
    final String requiredTargetCallDescriptor;
    final int requiredTargetCallCount;

    HookPlan(String id, String targetClassName, String methodName, String methodDescriptor) {
        this(id, targetClassName, methodName, methodDescriptor, "drainServer");
    }

    HookPlan(String id, String targetClassName, String methodName, String methodDescriptor, String bridgeMethod) {
        this(id, targetClassName, methodName, methodDescriptor, bridgeMethod, null, null, -1);
    }

    HookPlan(
        String id,
        String targetClassName,
        String methodName,
        String methodDescriptor,
        String bridgeMethod,
        String requiredCallerName,
        String requiredCallerDescriptor) {
        this(id, targetClassName, methodName, methodDescriptor, bridgeMethod,
            requiredCallerName, requiredCallerDescriptor, -1);
    }

    HookPlan(
        String id,
        String targetClassName,
        String methodName,
        String methodDescriptor,
        String bridgeMethod,
        String requiredCallerName,
        String requiredCallerDescriptor,
        int requiredCallCount) {
        this(id, targetClassName, methodName, methodDescriptor, bridgeMethod,
            requiredCallerName, requiredCallerDescriptor, requiredCallCount,
            null, null, -1);
    }

    HookPlan(
        String id,
        String targetClassName,
        String methodName,
        String methodDescriptor,
        String bridgeMethod,
        String requiredCallerName,
        String requiredCallerDescriptor,
        int requiredCallCount,
        String requiredTargetCallName,
        String requiredTargetCallDescriptor,
        int requiredTargetCallCount) {
        this.id = id;
        this.targetClassName = targetClassName;
        this.targetInternalName = targetClassName.replace('.', '/');
        this.methodName = methodName;
        this.methodDescriptor = methodDescriptor;
        this.bridgeMethod = bridgeMethod;
        this.requiredCallerName = requiredCallerName;
        this.requiredCallerDescriptor = requiredCallerDescriptor;
        this.requiredCallCount = requiredCallCount;
        this.requiredTargetCallName = requiredTargetCallName;
        this.requiredTargetCallDescriptor = requiredTargetCallDescriptor;
        this.requiredTargetCallCount = requiredTargetCallCount;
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
                "server-legacy-fabric-intermediary-method_3044-noargs-v1",
                "net.minecraft.server.MinecraftServer",
                "method_3044",
                "()V"),
            new HookPlan(
                "server-legacy-fabric-intermediary-method_20324-booleansupplier-v1",
                "net.minecraft.server.MinecraftServer",
                "method_20324",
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
                "()V"),
            new HookPlan(
                "server-vanilla-obfuscated-1.7.10-run-to-u-v1",
                "net.minecraft.server.MinecraftServer",
                "u",
                "()V",
                "drainServer",
                "run",
                "()V",
                2),
            new HookPlan(
                "server-vanilla-obfuscated-1.8.9-run-to-A-v1",
                "net.minecraft.server.MinecraftServer",
                "A",
                "()V",
                "drainServer",
                "run",
                "()V",
                2),
            new HookPlan(
                "server-vanilla-obfuscated-1.12.2-run-to-C-v1",
                "net.minecraft.server.MinecraftServer",
                "C",
                "()V",
                "drainServer",
                "run",
                "()V"),
            new HookPlan(
                "server-vanilla-obfuscated-run-to-a-booleansupplier-v1",
                "net.minecraft.server.MinecraftServer",
                "a",
                "(Ljava/util/function/BooleanSupplier;)V",
                "drainServer",
                "run",
                "()V"),
            new HookPlan(
                "server-vanilla-obfuscated-w-to-a-v1",
                "net.minecraft.server.MinecraftServer",
                "a",
                "(Ljava/util/function/BooleanSupplier;)V",
                "drainServer",
                "w",
                "()V"),
            new HookPlan(
                "server-vanilla-obfuscated-1.17.1-x-to-a-v1",
                "net.minecraft.server.MinecraftServer",
                "a",
                "(Ljava/util/function/BooleanSupplier;)V",
                "drainServer",
                "x",
                "()V"),
            new HookPlan(
                "server-vanilla-obfuscated-1.21.4-y-to-a-v1",
                "net.minecraft.server.MinecraftServer",
                "a",
                "(Ljava/util/function/BooleanSupplier;)V",
                "drainServer",
                "y",
                "()V"),
            new HookPlan(
                "server-vanilla-obfuscated-1.21.9-C-to-a-v1",
                "net.minecraft.server.MinecraftServer",
                "a",
                "(Ljava/util/function/BooleanSupplier;)V",
                "drainServer",
                "C",
                "()V"),
            new HookPlan(
                "server-vanilla-obfuscated-1.21.11-bZ-to-a-v1",
                "net.minecraft.server.MinecraftServer",
                "a",
                "(Ljava/util/function/BooleanSupplier;)V",
                "drainServer",
                "b",
                "(Z)V"),
            new HookPlan(
                "server-vanilla-obfuscated-v-to-a-booleansupplier-v1",
                "net.minecraft.server.MinecraftServer",
                "a",
                "(Ljava/util/function/BooleanSupplier;)V",
                "drainServer",
                "v",
                "()V"),
            new HookPlan(
                "server-vanilla-obfuscated-1.13-run-to-v-v1",
                "net.minecraft.server.MinecraftServer",
                "v",
                "()V",
                "drainServer",
                "run",
                "()V",
                -1,
                "w",
                "()V",
                1),
            new HookPlan(
                "server-vanilla-obfuscated-1.8.1-run-to-z-v1",
                "net.minecraft.server.MinecraftServer",
                "z",
                "()V",
                "drainServer",
                "run",
                "()V",
                2),
            new HookPlan(
                "server-vanilla-obfuscated-1.8-run-to-y-v1",
                "net.minecraft.server.MinecraftServer",
                "y",
                "()V",
                "drainServer",
                "run",
                "()V",
                2)));
    }

    static List<HookPlan> clientPlans() {
        List<HookPlan> plans = new ArrayList<HookPlan>(Arrays.asList(
            new HookPlan(
                "client-mojmap-tick-v1",
                "net.minecraft.client.Minecraft",
                "tick",
                "()V",
                "drainClient"),
            new HookPlan(
                "client-fabric-intermediary-method_1574-v1",
                "net.minecraft.class_310",
                "method_1574",
                "()V",
                "drainClient"),
            new HookPlan(
                "client-legacy-fabric-intermediary-method_2954-v1",
                "net.minecraft.class_1600",
                "method_2954",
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
                "drainClient"),
            new HookPlan(
                "client-vanilla-obfuscated-1.20.1-enn-s-v1",
                "enn",
                "s",
                "()V",
                "drainClient",
                "f",
                "(Z)V",
                1),
            new HookPlan(
                "client-vanilla-obfuscated-1.21.4-flk-t-v1",
                "flk",
                "t",
                "()V",
                "drainClient",
                "c",
                "(Z)V",
                1)));
        addVanillaClientPlan(plans, "cyc", "m", "e");
        addVanillaClientPlan(plans, "dbl", "n", "d");
        addVanillaClientPlan(plans, "dbn", "p", "d");
        addVanillaClientPlan(plans, "dlx", "q", "e");
        addVanillaClientPlan(plans, "djw", "q", "e");
        addVanillaClientPlan(plans, "djz", "q", "e");
        addVanillaClientPlan(plans, "dvo", "q", "f");
        addVanillaClientPlan(plans, "dvp", "q", "f");
        addVanillaClientPlan(plans, "dxo", "q", "f");
        addVanillaClientPlan(plans, "dyr", "q", "f");
        addVanillaClientPlan(plans, "eev", "q", "f");
        addVanillaClientPlan(plans, "efu", "q", "f");
        addVanillaClientPlan(plans, "ejf", "s", "f");
        addVanillaClientPlan(plans, "emh", "s", "f");
        addVanillaClientPlan(plans, "eqv", "t", "d");
        addVanillaClientPlan(plans, "evi", "s", "d");
        addVanillaClientPlan(plans, "ffg", "t", "c");
        addVanillaClientPlan(plans, "ffh", "t", "c");
        addVanillaClientPlan(plans, "fgo", "t", "c");
        addVanillaClientPlan(plans, "fmf", "t", "c");
        addVanillaClientPlan(plans, "fmg", "t", "c");
        addVanillaClientPlan(plans, "fqq", "t", "c");
        addVanillaClientPlan(plans, "fud", "t", "c");
        addVanillaClientPlan(plans, "fue", "t", "c");
        addVanillaClientPlan(plans, "fzz", "x", "c");
        addVanillaClientPlan(plans, "gfj", "x", "d");
        addVanillaClientPlan(plans, "cft", "m", "c");
        addVanillaClientPlan(plans, "bib", "t", "az", "()V");
        addVanillaClientPlan(plans, "bes", "t", "av", "()V");
        addVanillaClientPlan(plans, "bcx", "t", "av", "()V");
        addVanillaClientPlan(plans, "bcd", "t", "av", "()V");
        addVanillaClientPlan(plans, "ave", "s", "av", "()V");
        addVanillaClientPlan(plans, "avf", "s", "av", "()V");
        addVanillaClientPlan(plans, "bss", "r", "at", "()V");
        addVanillaClientPlan(plans, "bsu", "r", "as", "()V");
        addVanillaClientPlan(plans, "bao", "p", "ak", "()V");
        addVanillaClientPlan(plans, "cvo", "m", "e");
        addVanillaClientPlan(plans, "cvk", "m", "e");
        addVanillaClientPlan(plans, "cvi", "n", "d");
        addVanillaClientPlan(plans, "cfs", "m", "c");
        addVanillaClientPlan(plans, "cfi", "m", "c");
        addVanillaClientPlan(plans, "bhz", "t", "az", "()V");
        addVanillaClientPlan(plans, "beq", "t", "av", "()V");
        addVanillaClientPlan(plans, "bcc", "t", "av", "()V");
        addVanillaClientPlan(plans, "bcf", "t", "av", "()V");
        return Collections.unmodifiableList(plans);
    }

    private static void addVanillaClientPlan(
        List<HookPlan> plans,
        String targetClassName,
        String methodName,
        String callerName) {
        addVanillaClientPlan(plans, targetClassName, methodName, callerName, "(Z)V");
    }

    private static void addVanillaClientPlan(
        List<HookPlan> plans,
        String targetClassName,
        String methodName,
        String callerName,
        String callerDescriptor) {
        plans.add(new HookPlan(
            "client-vanilla-obfuscated-" + targetClassName + '-' + methodName + "-v1",
            targetClassName,
            methodName,
            "()V",
            "drainClient",
            callerName,
            callerDescriptor,
            1));
    }

    /**
     * A namespace-specific runtime symbol is stronger evidence than a structural match against
     * an obfuscated fallback. The latter deliberately stays available for plain Vanilla, but it
     * must not make an SRG, intermediary, or Mojmap class ambiguous merely because an unrelated
     * one-letter method has the same old call shape.
     */
    int evidencePriority() {
        return id.contains("-vanilla-obfuscated-") ? 0 : 1;
    }

    boolean matches(byte[] baseline) {
        ClassReader reader = new ClassReader(baseline);
        if (!targetInternalName.equals(reader.getClassName())) return false;

        final int[] targetMethods = new int[1];
        final int[] requiredCallers = new int[1];
        final int[] requiredCalls = new int[1];
        final int[] requiredTargetCalls = new int[1];
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                final boolean target = methodName.equals(name) && methodDescriptor.equals(descriptor);
                final boolean caller = requiredCallerName != null
                    && requiredCallerName.equals(name)
                    && requiredCallerDescriptor.equals(descriptor);
                if (target) targetMethods[0]++;
                if (caller) requiredCallers[0]++;
                if (!target && !caller) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(
                        int opcode,
                        String owner,
                        String calledName,
                        String calledDescriptor,
                        boolean isInterface) {
                        if (caller && targetInternalName.equals(owner)
                            && methodName.equals(calledName)
                            && methodDescriptor.equals(calledDescriptor)) requiredCalls[0]++;
                        if (target && targetInternalName.equals(owner)
                            && requiredTargetCallName != null
                            && requiredTargetCallName.equals(calledName)
                            && requiredTargetCallDescriptor.equals(calledDescriptor)) {
                            requiredTargetCalls[0]++;
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return targetMethods[0] == 1
            && (requiredCallerName == null || (requiredCallers[0] == 1
                && (requiredCallCount < 0 ? requiredCalls[0] > 0 : requiredCalls[0] == requiredCallCount)))
            && (requiredTargetCallName == null || (requiredTargetCallCount < 0
                ? requiredTargetCalls[0] > 0
                : requiredTargetCalls[0] == requiredTargetCallCount));
    }

    byte[] prepare(byte[] baseline) {
        if (hasBridgeCall(baseline)) return baseline.clone();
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

    boolean hasBridgeCall(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        if (!targetInternalName.equals(reader.getClassName())) return false;
        final int[] calls = new int[1];
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                if (!methodName.equals(name) || !methodDescriptor.equals(descriptor)) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(
                        int opcode,
                        String owner,
                        String calledName,
                        String calledDescriptor,
                        boolean isInterface) {
                        if (opcode == Opcodes.INVOKESTATIC
                            && BRIDGE_OWNER.equals(owner)
                            && bridgeMethod.equals(calledName)
                            && BRIDGE_DESCRIPTOR.equals(calledDescriptor)) calls[0]++;
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return calls[0] > 0;
    }
}
