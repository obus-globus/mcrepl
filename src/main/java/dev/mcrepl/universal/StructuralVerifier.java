package dev.mcrepl.universal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Fail-closed schema comparison for retransformation candidates. */
final class StructuralVerifier {
    private StructuralVerifier() {}

    static void verifyMethodBodyOnly(byte[] baseline, byte[] candidate) {
        verifyMethodBodyOnly(baseline, candidate, 0);
    }

    static void verifyMethodBodyOnly(byte[] baseline, byte[] candidate, int minimumVersion) {
        Shape before = read(baseline);
        Shape after = read(candidate);
        require(Math.max(before.version, minimumVersion) == after.version,
            "class-file version changed outside the permitted minimum upgrade");
        require(before.access == after.access, "class access changed");
        require(equal(before.name, after.name), "class name changed");
        require(equal(before.superName, after.superName), "superclass changed");
        require(before.interfaces.equals(after.interfaces), "interfaces changed");
        require(equal(before.nestHost, after.nestHost)
            && before.nestMembers.equals(after.nestMembers), "nest metadata changed");
        require(before.permittedSubclasses.equals(after.permittedSubclasses),
            "permitted subclasses changed");
        require(before.fields.equals(after.fields), "field schema changed");
        require(before.methods.equals(after.methods), "method schema changed");
    }

    private static Shape read(byte[] bytes) {
        final Shape shape = new Shape();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visit(
                int version,
                int access,
                String name,
                String signature,
                String superName,
                String[] interfaces) {
                shape.version = version;
                shape.access = access;
                shape.name = name;
                shape.superName = superName;
                shape.interfaces.addAll(Arrays.asList(interfaces == null ? new String[0] : interfaces));
            }

            @Override
            public void visitNestHost(String nestHost) {
                shape.nestHost = nestHost;
            }

            @Override
            public void visitNestMember(String nestMember) {
                shape.nestMembers.add(nestMember);
            }

            @Override
            public void visitPermittedSubclass(String permittedSubclass) {
                shape.permittedSubclasses.add(permittedSubclass);
            }

            @Override
            public FieldVisitor visitField(
                int access,
                String name,
                String descriptor,
                String signature,
                Object value) {
                shape.fields.add(access + " " + name + " " + descriptor + " " + String.valueOf(signature));
                return null;
            }

            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                shape.methods.add(access + " " + name + " " + descriptor + " " + String.valueOf(signature)
                    + " " + Arrays.toString(exceptions == null ? new String[0] : exceptions));
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return shape;
    }

    private static boolean equal(Object left, Object right) {
        return left == null ? right == null : left.equals(right);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException("schema verification failed: " + message);
    }

    private static final class Shape {
        int version;
        int access;
        String name;
        String superName;
        final List<String> interfaces = new ArrayList<String>();
        String nestHost;
        final List<String> nestMembers = new ArrayList<String>();
        final List<String> permittedSubclasses = new ArrayList<String>();
        final List<String> fields = new ArrayList<String>();
        final List<String> methods = new ArrayList<String>();
    }
}
