package dev.mcrepl.universal;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Reports every instruction that is not a plain opcode, so a subclass can notice what separates an
 * allocation from its duplicate. Subclasses that override the method, field, or type visits call
 * {@link #operandInstruction} themselves.
 */
abstract class InstructionVisitor extends MethodVisitor {
    InstructionVisitor(MethodVisitor downstream) {
        super(Opcodes.ASM9, downstream);
    }

    /** Called before each visited instruction other than {@link #visitInsn}. */
    abstract void operandInstruction();

    @Override
    public void visitIntInsn(int opcode, int operand) {
        operandInstruction();
        super.visitIntInsn(opcode, operand);
    }

    @Override
    public void visitVarInsn(int opcode, int variable) {
        operandInstruction();
        super.visitVarInsn(opcode, variable);
    }

    @Override
    public void visitTypeInsn(int opcode, String type) {
        operandInstruction();
        super.visitTypeInsn(opcode, type);
    }

    @Override
    public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
        operandInstruction();
        super.visitFieldInsn(opcode, owner, name, descriptor);
    }

    @Override
    public void visitMethodInsn(
        int opcode, String owner, String name, String descriptor, boolean ownerInterface) {
        operandInstruction();
        super.visitMethodInsn(opcode, owner, name, descriptor, ownerInterface);
    }

    @Override
    public void visitInvokeDynamicInsn(
        String name, String descriptor, Handle bootstrap, Object... arguments) {
        operandInstruction();
        super.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
    }

    @Override
    public void visitJumpInsn(int opcode, Label label) {
        operandInstruction();
        super.visitJumpInsn(opcode, label);
    }

    @Override
    public void visitLdcInsn(Object value) {
        operandInstruction();
        super.visitLdcInsn(value);
    }

    @Override
    public void visitIincInsn(int variable, int increment) {
        operandInstruction();
        super.visitIincInsn(variable, increment);
    }

    @Override
    public void visitTableSwitchInsn(int minimum, int maximum, Label fallback, Label... labels) {
        operandInstruction();
        super.visitTableSwitchInsn(minimum, maximum, fallback, labels);
    }

    @Override
    public void visitLookupSwitchInsn(Label fallback, int[] keys, Label[] labels) {
        operandInstruction();
        super.visitLookupSwitchInsn(fallback, keys, labels);
    }

    @Override
    public void visitMultiANewArrayInsn(String descriptor, int dimensions) {
        operandInstruction();
        super.visitMultiANewArrayInsn(descriptor, dimensions);
    }
}
