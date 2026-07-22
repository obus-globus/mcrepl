package dev.mcrepl.universal;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Remaps only explicitly typed mcREPL Mixin selector strings; arbitrary constants remain untouched. */
final class MixinSelectorRemapper {
    private static final String MIXIN = "Ldev/mcrepl/api/mixin/Mixin;";
    private static final String INJECT = "Ldev/mcrepl/api/mixin/Inject;";

    private MixinSelectorRemapper() {}

    static byte[] remap(byte[] original, final NameMappings.View mappings) {
        final String[] targetOwner = new String[1];
        ClassReader reader = new ClassReader(original);
        ClassWriter writer = new ClassWriter(reader, 0);
        ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                AnnotationVisitor downstream = super.visitAnnotation(descriptor, visible);
                if (!MIXIN.equals(descriptor)) return downstream;
                return new AnnotationVisitor(Opcodes.ASM9, downstream) {
                    @Override
                    public void visit(String name, Object value) {
                        if ("value".equals(name) && value instanceof Type) {
                            Type type = (Type) value;
                            if (type.getSort() != Type.OBJECT) {
                                throw new IllegalArgumentException("@Mixin target must be an object class literal");
                            }
                            targetOwner[0] = type.getInternalName();
                        }
                        super.visit(name, value);
                    }
                };
            }

            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                MethodVisitor downstream = super.visitMethod(access, name, descriptor, signature, exceptions);
                return new MethodVisitor(Opcodes.ASM9, downstream) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        AnnotationVisitor target = super.visitAnnotation(annotation, visible);
                        if (!INJECT.equals(annotation)) return target;
                        return new AnnotationVisitor(Opcodes.ASM9, target) {
                            @Override
                            public void visit(String element, Object value) {
                                Object mapped = value;
                                if ("method".equals(element) && value instanceof String) {
                                    String owner = targetOwner[0];
                                    if (owner == null) {
                                        throw new IllegalArgumentException("@Inject method has no enclosing @Mixin target");
                                    }
                                    String targetDescriptor = targetDescriptor(descriptor, owner, access);
                                    mapped = mappings.mapMethodName(owner, (String) value, targetDescriptor);
                                }
                                super.visit(element, mapped);
                            }
                        };
                    }
                };
            }
        };
        reader.accept(visitor, 0);
        return writer.toByteArray();
    }

    static String targetDescriptor(String handlerDescriptor, String owner, int access) {
        if ((access & Opcodes.ACC_STATIC) == 0) {
            throw new IllegalArgumentException("mcREPL @Inject handler must be static");
        }
        Type handler = Type.getMethodType(handlerDescriptor);
        if (!Type.VOID_TYPE.equals(handler.getReturnType())) {
            throw new IllegalArgumentException("mcREPL @Inject handler must return void");
        }
        Type[] arguments = handler.getArgumentTypes();
        if (arguments.length == 0 || arguments[0].getSort() != Type.OBJECT
            || !owner.equals(arguments[0].getInternalName())) {
            throw new IllegalArgumentException(
                "mcREPL @Inject handler must receive its @Mixin target as the first parameter");
        }
        Type[] targetArguments = new Type[arguments.length - 1];
        System.arraycopy(arguments, 1, targetArguments, 0, targetArguments.length);
        return Type.getMethodDescriptor(Type.VOID_TYPE, targetArguments);
    }
}
