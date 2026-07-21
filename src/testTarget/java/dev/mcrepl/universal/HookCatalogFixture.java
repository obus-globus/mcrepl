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
        verifyOldVanillaCollision(
            "server-vanilla-obfuscated-1.7.10-run-to-u-v1",
            "server-vanilla-obfuscated-1.12.2-run-to-C-v1",
            0);
        verifyOldVanillaCollision(
            "server-vanilla-obfuscated-1.12.2-run-to-C-v1",
            "server-vanilla-obfuscated-1.7.10-run-to-u-v1",
            3);
        verifyNamespaceEvidencePrecedence();
        System.out.println("PASS: hook catalog server=" + HookPlan.serverPlans().size()
            + " client=" + HookPlan.clientPlans().size());
    }

    private static void verifyNamespaceEvidencePrecedence() {
        List<HookPlan> plans = HookPlan.serverPlans();
        HookPlan structural = find(plans, "server-vanilla-obfuscated-1.12.2-run-to-C-v1");
        HookPlan srg = find(plans, "server-forge-srg-func_71217_p-noargs-v1");
        byte[] baseline = fixture(structural, srg, 0);
        java.util.ArrayList<HookPlan> matches = new java.util.ArrayList<HookPlan>();
        for (HookPlan candidate : plans) if (candidate.matches(baseline)) matches.add(candidate);
        if (matches.size() != 2) {
            throw new AssertionError("SRG precedence fixture matched " + matches.size() + " plans");
        }
        HookPlan selected = HookManager.selectUniqueStrongestPlan(matches);
        if (selected != srg) {
            throw new AssertionError("SRG evidence did not outrank structural fallback: "
                + (selected == null ? "ambiguous" : selected.id));
        }
    }

    private static void verifyOldVanillaCollision(String selectedId, String decoyId, int decoyCalls) {
        List<HookPlan> plans = HookPlan.serverPlans();
        HookPlan selected = find(plans, selectedId);
        HookPlan decoy = find(plans, decoyId);
        byte[] baseline = fixture(selected, decoy, decoyCalls);
        int matches = 0;
        HookPlan matched = null;
        for (HookPlan candidate : plans) {
            if (!candidate.matches(baseline)) continue;
            matches++;
            matched = candidate;
        }
        if (matches != 1 || matched != selected) {
            throw new AssertionError(selectedId + " collision fixture matched " + matches
                + " plans; selected=" + (matched == null ? "none" : matched.id));
        }
    }

    private static HookPlan find(List<HookPlan> plans, String id) {
        for (HookPlan plan : plans) if (id.equals(plan.id)) return plan;
        throw new AssertionError("missing hook plan " + id);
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
        return fixture(plan, null, 0);
    }

    private static byte[] fixture(HookPlan plan, HookPlan decoy, int decoyCalls) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, plan.targetInternalName, null, "java/lang/Object", null);
        MethodVisitor constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();
        writeTarget(writer, plan);
        if (decoy != null) writeTarget(writer, decoy);
        if (plan.requiredCallerName != null) {
            MethodVisitor caller = writer.visitMethod(Opcodes.ACC_PROTECTED, plan.requiredCallerName,
                plan.requiredCallerDescriptor, null, null);
            caller.visitCode();
            writeCalls(caller, plan, plan.requiredCallCount < 0 ? 1 : plan.requiredCallCount);
            if (decoy != null && plan.requiredCallerName.equals(decoy.requiredCallerName)
                && plan.requiredCallerDescriptor.equals(decoy.requiredCallerDescriptor)) {
                writeCalls(caller, decoy, decoyCalls);
            }
            caller.visitInsn(Opcodes.RETURN);
            caller.visitMaxs(2, 1);
            caller.visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void writeTarget(ClassWriter writer, HookPlan plan) {
        MethodVisitor target = writer.visitMethod(Opcodes.ACC_PROTECTED, plan.methodName,
            plan.methodDescriptor, null, null);
        target.visitCode();
        if (plan.requiredTargetCallName != null) {
            int calls = plan.requiredTargetCallCount < 0 ? 1 : plan.requiredTargetCallCount;
            for (int index = 0; index < calls; index++) {
                target.visitVarInsn(Opcodes.ALOAD, 0);
                target.visitMethodInsn(Opcodes.INVOKEVIRTUAL, plan.targetInternalName,
                    plan.requiredTargetCallName, plan.requiredTargetCallDescriptor, false);
            }
        }
        target.visitInsn(Opcodes.RETURN);
        target.visitMaxs(1, argumentSlots(plan.methodDescriptor) + 1);
        target.visitEnd();
    }

    private static void writeCalls(MethodVisitor caller, HookPlan plan, int callCount) {
        for (int index = 0; index < callCount; index++) {
            caller.visitVarInsn(Opcodes.ALOAD, 0);
            if (!"()V".equals(plan.methodDescriptor)) caller.visitInsn(Opcodes.ACONST_NULL);
            caller.visitMethodInsn(Opcodes.INVOKEVIRTUAL, plan.targetInternalName,
                plan.methodName, plan.methodDescriptor, false);
        }
    }

    private static int argumentSlots(String descriptor) {
        return "()V".equals(descriptor) ? 0 : 1;
    }
}
