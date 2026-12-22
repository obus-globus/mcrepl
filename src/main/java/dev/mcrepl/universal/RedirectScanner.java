package dev.mcrepl.universal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.Opcodes;

/**
 * Finds the operations an {@code @Redirect} can select in one method body. Compile validation and
 * installation both count matches through this scanner, so an ordinal means the same in each.
 */
abstract class RedirectScanner extends InstructionVisitor {
    private final List<Allocation> pending = new ArrayList<Allocation>();
    private final Map<String, Integer> ownerOrdinals = new HashMap<String, Integer>();
    private Allocation awaitingDuplicate;

    RedirectScanner() {
        super(null);
    }

    /** A call or field access other than the constructor call of a scanned allocation. */
    abstract void operation(int opcode, String owner, String name, String descriptor);

    /** The constructor call that initializes {@code allocation}. */
    abstract void constructed(Allocation allocation, String descriptor);

    /** Whether an opcode performs the selected kind of operation on a static or instance member. */
    static boolean performs(String kind, boolean operationStatic, int opcode) {
        if ("INVOKE".equals(kind)) {
            return opcode >= Opcodes.INVOKEVIRTUAL && opcode <= Opcodes.INVOKEINTERFACE
                && (opcode == Opcodes.INVOKESTATIC) == operationStatic;
        }
        if ("FIELD_GET".equals(kind)) {
            return opcode == (operationStatic ? Opcodes.GETSTATIC : Opcodes.GETFIELD);
        }
        return "FIELD_SET".equals(kind)
            && opcode == (operationStatic ? Opcodes.PUTSTATIC : Opcodes.PUTFIELD);
    }

    @Override
    void operandInstruction() {
        awaitingDuplicate = null;
    }

    @Override
    public void visitInsn(int opcode) {
        if (awaitingDuplicate != null) {
            awaitingDuplicate.canonical = opcode == Opcodes.DUP;
            awaitingDuplicate = null;
        }
    }

    @Override
    public void visitTypeInsn(int opcode, String owner) {
        operandInstruction();
        if (opcode != Opcodes.NEW) return;
        Integer previous = ownerOrdinals.get(owner);
        int ordinal = previous == null ? 0 : previous.intValue();
        ownerOrdinals.put(owner, Integer.valueOf(ordinal + 1));
        Allocation allocation = new Allocation(owner, ordinal);
        pending.add(allocation);
        awaitingDuplicate = allocation;
    }

    @Override
    public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
        operandInstruction();
        operation(opcode, owner, name, descriptor);
    }

    @Override
    public void visitMethodInsn(
        int opcode, String owner, String name, String descriptor, boolean ownerInterface) {
        operandInstruction();
        Allocation allocation = opcode == Opcodes.INVOKESPECIAL && "<init>".equals(name)
            ? removePending(owner) : null;
        if (allocation == null) operation(opcode, owner, name, descriptor);
        else constructed(allocation, descriptor);
    }

    private Allocation removePending(String owner) {
        for (int index = pending.size() - 1; index >= 0; index--) {
            if (owner.equals(pending.get(index).owner)) return pending.remove(index);
        }
        return null;
    }

    static final class Allocation {
        final String owner;
        /** Position among the method's allocations of this type, in bytecode order. */
        final int ownerOrdinal;
        /** Whether DUP follows directly, as in every allocation javac emits for a used value. */
        boolean canonical;

        Allocation(String owner, int ownerOrdinal) {
            this.owner = owner;
            this.ownerOrdinal = ownerOrdinal;
        }
    }
}
