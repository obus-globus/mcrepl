package dev.mcrepl.universal;

import java.util.List;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Verifies every catalog entry against its exact runtime method shape. */
public final class HookCatalogFixture {
    private HookCatalogFixture() {}

    public static void main(String[] arguments) {
        verifyLane(HookPlan.serverPlans(), "drainServer");
        verifyLane(HookPlan.clientPlans(), "drainClient");
        System.out.println("PASS: hook catalog server=" + HookPlan.serverPlans().size()
            + " client=" + HookPlan.clientPlans().size());
    }

    private static void verifyLane(List<HookPlan> plans, String expectedBridge) {
        for (int index = 0; index < plans.size(); index++) {
            HookPlan selected = plans.get(index);
            if (!expectedBridge.equals(selected.bridgeMethod)) {
                throw new AssertionError(selected.id + " uses bridge " + selected.bridgeMethod);
            }
            byte[] baseline = fixture(selected);
            int matches = 0;
            for (HookPlan candidate : plans) if (candidate.matches(baseline)) matches++;
            if (matches != 1) {
                throw new AssertionError(selected.id + " matched " + matches + " catalog entries");
            }
            byte[] transformed = selected.prepare(baseline);
            StructuralVerifier.verifyMethodBodyOnly(baseline, transformed);
        }
    }

    private static byte[] fixture(HookPlan plan) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, plan.targetInternalName, null, "java/lang/Object", null);
        MethodVisitor constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();
        MethodVisitor target = writer.visitMethod(Opcodes.ACC_PROTECTED, plan.methodName,
            plan.methodDescriptor, null, null);
        target.visitCode();
        target.visitInsn(Opcodes.RETURN);
        target.visitMaxs(0, argumentSlots(plan.methodDescriptor) + 1);
        target.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static int argumentSlots(String descriptor) {
        return "()V".equals(descriptor) ? 0 : 1;
    }
}
