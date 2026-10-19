package dev.mcrepl.universal;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/** Execution-lane names and the CLI's choice of lane for a managed run. */
final class ExecutionModes {
    static final String ASYNC = "async";
    private static final String REPL_MODE_DESCRIPTOR = "Ldev/mcrepl/api/ReplMode;";

    private ExecutionModes() {}

    static boolean supported(String mode) {
        return ASYNC.equals(mode) || "client-main".equals(mode) || "server-main".equals(mode);
    }

    static String require(String mode) {
        if (!supported(mode)) throw new IllegalArgumentException("unsupported execution mode: " + mode);
        return mode;
    }

    /** Returns the entry class's {@code @ReplMode} lane, or null when it declares none. */
    static String declared(byte[] entryClass) {
        final String[] mode = new String[1];
        new ClassReader(entryClass).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (!REPL_MODE_DESCRIPTOR.equals(descriptor)) return null;
                return new AnnotationVisitor(Opcodes.ASM9) {
                    @Override
                    public void visit(String name, Object value) {
                        if ("value".equals(name)) mode[0] = String.valueOf(value);
                    }
                };
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (mode[0] == null) return null;
        if (!supported(mode[0])) {
            throw new IllegalArgumentException("@ReplMode declares unsupported execution mode " + mode[0]);
        }
        return mode[0];
    }

    /**
     * Chooses the lane for a managed run: an explicit --mode, then the entry class's
     * {@code @ReplMode}, then (for a replacement) the lane of the installed generation, else async.
     * {@code installedMode} may carry an already-fetched installed lane; when it is null and a
     * replacement needs it, the target is asked.
     */
    static String select(
        String pid,
        String identity,
        String explicit,
        String declared,
        boolean replace,
        String installedMode) throws Exception {
        if (explicit != null) return explicit;
        if (declared != null) {
            System.err.println("[mcrepl] executionMode=" + declared + " (declared by @ReplMode)");
            return declared;
        }
        if (replace) {
            String installed = installedMode;
            if (installed == null) {
                ReplArtifactAction.Installed record = ReplArtifactAction.installed(pid).find(identity);
                installed = record == null ? null : record.executionMode;
            }
            if (supported(installed)) {
                System.err.println("[mcrepl] executionMode=" + installed + " (kept from installed generation)");
                return installed;
            }
        }
        return ASYNC;
    }
}
