package dev.mcrepl.universal;

import java.util.Arrays;
import java.util.Set;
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
    private static final String REPLACE = "Ldev/mcrepl/api/mixin/Replace;";
    private static final String MODIFY_RETURN = "Ldev/mcrepl/api/mixin/ModifyReturn;";
    private static final String REDIRECT = "Ldev/mcrepl/api/mixin/Redirect;";
    private static final String AT = "Ldev/mcrepl/api/mixin/At;";

    private MixinSelectorRemapper() {}

    /**
     * Remaps selector strings in the source namespace. {@code staticHandlers} names the handlers
     * (see {@link #handlerKey}) that compile validation resolved to a static target although
     * their first target-argument is the target class itself.
     */
    static byte[] remap(
        byte[] original,
        final NameMappings.View mappings,
        final Set<String> staticHandlers) {
        final String[] targetOwner = new String[1];
        final String[] className = new String[1];
        ClassReader reader = new ClassReader(original);
        ClassWriter writer = new ClassWriter(reader, 0);
        ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public void visit(
                int version,
                int access,
                String name,
                String signature,
                String superName,
                String[] interfaces) {
                className[0] = name;
                super.visit(version, access, name, signature, superName, interfaces);
            }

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
                final int access,
                final String name,
                final String descriptor,
                String signature,
                String[] exceptions) {
                MethodVisitor downstream = super.visitMethod(access, name, descriptor, signature, exceptions);
                return new MethodVisitor(Opcodes.ASM9, downstream) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        AnnotationVisitor target = super.visitAnnotation(annotation, visible);
                        final String operation = INJECT.equals(annotation) ? "INJECT"
                            : REPLACE.equals(annotation) ? "REPLACE"
                            : MODIFY_RETURN.equals(annotation) ? "MODIFY_RETURN"
                            : REDIRECT.equals(annotation) ? "REDIRECT"
                            : null;
                        if (operation == null) return target;
                        return new AnnotationVisitor(Opcodes.ASM9, target) {
                            private String selectedMethod;
                            private String selectedMethodDescriptor;
                            private boolean staticTarget;
                            private String atKind;
                            private Type selectedOwner;
                            private String selectedName;
                            private int selectedOrdinal = -1;
                            private boolean selectAll;

                            @Override
                            public void visit(String element, Object value) {
                                if ("method".equals(element) && value instanceof String) {
                                    selectedMethod = (String) value;
                                    return;
                                }
                                if ("REDIRECT".equals(operation)
                                    && "descriptor".equals(element)
                                    && value instanceof String) {
                                    selectedMethodDescriptor = (String) value;
                                    return;
                                }
                                if ("staticTarget".equals(element) && value instanceof Boolean) {
                                    staticTarget = ((Boolean) value).booleanValue();
                                    if ("REDIRECT".equals(operation)) return;
                                }
                                super.visit(element, value);
                            }

                            @Override
                            public AnnotationVisitor visitAnnotation(
                                String element,
                                String annotationDescriptor) {
                                if (!"REDIRECT".equals(operation)
                                    || !"at".equals(element)
                                    || !AT.equals(annotationDescriptor)) {
                                    return super.visitAnnotation(element, annotationDescriptor);
                                }
                                return new AnnotationVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visit(String name, Object value) {
                                        if ("value".equals(name) && value instanceof String) {
                                            atKind = ((String) value).trim().toUpperCase(
                                                java.util.Locale.ROOT);
                                        } else if ("owner".equals(name) && value instanceof Type) {
                                            selectedOwner = (Type) value;
                                        } else if ("name".equals(name) && value instanceof String) {
                                            selectedName = (String) value;
                                        } else if ("ordinal".equals(name)
                                            && value instanceof Integer) {
                                            selectedOrdinal = ((Integer) value).intValue();
                                        } else if ("all".equals(name)
                                            && value instanceof Boolean) {
                                            selectAll = ((Boolean) value).booleanValue();
                                        }
                                    }
                                };
                            }

                            @Override
                            public void visitEnd() {
                                if (selectedMethod == null) {
                                    throw new IllegalArgumentException(
                                        operation + " method selector is absent");
                                }
                                String owner = targetOwner[0];
                                if (owner == null) {
                                    throw new IllegalArgumentException(
                                        "Mixin handler has no enclosing @Mixin target");
                                }
                                if ("REDIRECT".equals(operation)) {
                                    remapRedirect(
                                        target,
                                        mappings,
                                        owner,
                                        descriptor,
                                        access,
                                        selectedMethod,
                                        selectedMethodDescriptor,
                                        atKind,
                                        selectedOwner,
                                        selectedName,
                                        selectedOrdinal,
                                        selectAll,
                                        staticTarget);
                                    super.visitEnd();
                                    return;
                                }
                                requireHandlerShape(operation, access, descriptor);
                                boolean ownerLeading =
                                    mayTargetInstance(operation, descriptor, owner);
                                boolean instance = ownerLeading && !staticTarget
                                    && !staticHandlers.contains(
                                        handlerKey(className[0], name, descriptor));
                                super.visit("method", mappings.mapMethodName(
                                    owner,
                                    selectedMethod,
                                    targetDescriptor(operation, descriptor, instance)));
                                // Later mapping stages and the runtime no longer see the
                                // source classpath that proved this owner-leading handler static.
                                if (ownerLeading && !instance && !staticTarget) {
                                    super.visit("staticTarget", Boolean.TRUE);
                                }
                                super.visitEnd();
                            }
                        };
                    }
                };
            }
        };
        reader.accept(visitor, 0);
        return writer.toByteArray();
    }

    private static void remapRedirect(
        AnnotationVisitor annotation,
        NameMappings.View mappings,
        String targetOwner,
        String handlerDescriptor,
        int handlerAccess,
        String selectedMethod,
        String selectedMethodDescriptor,
        String kind,
        Type selectedOwner,
        String selectedName,
        int ordinal,
        boolean all,
        boolean staticTarget) {
        requireStatic(handlerAccess, "@Redirect");
        if (selectedMethodDescriptor == null) {
            throw new IllegalArgumentException("@Redirect target method descriptor is absent");
        }
        try {
            Type.getMethodType(selectedMethodDescriptor);
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException(
                "invalid @Redirect target method descriptor " + selectedMethodDescriptor,
                malformed);
        }
        if (!"INVOKE".equals(kind)
            && !"FIELD_GET".equals(kind)
            && !"FIELD_SET".equals(kind)
            && !"NEW".equals(kind)) {
            throw new IllegalArgumentException("unsupported @Redirect @At(" + kind + ")");
        }
        if (selectedOwner == null || selectedOwner.getSort() != Type.OBJECT
            || (!"NEW".equals(kind)
                && (selectedName == null || selectedName.trim().isEmpty()))) {
            throw new IllegalArgumentException("@Redirect exact operation selector is incomplete");
        }
        if ("NEW".equals(kind)
            && selectedName != null && !selectedName.trim().isEmpty()
            && !"<init>".equals(selectedName.trim())) {
            throw new IllegalArgumentException(
                "@Redirect NEW must omit @At(name) or use <init>");
        }
        if (all == (ordinal >= 0)) {
            throw new IllegalArgumentException(
                "@Redirect must select exactly one of ordinal>=0 or all=true");
        }
        String operationOwner = selectedOwner.getInternalName();
        String operationDescriptor = redirectDescriptor(
            handlerDescriptor, operationOwner, kind, staticTarget);
        String mappedMethodDescriptor = mappings.mapMethodDesc(selectedMethodDescriptor);
        annotation.visit("method", mappings.mapMethodName(
            targetOwner, selectedMethod, selectedMethodDescriptor));
        annotation.visit("descriptor", mappedMethodDescriptor);
        if (staticTarget) annotation.visit("staticTarget", Boolean.TRUE);
        AnnotationVisitor at = annotation.visitAnnotation("at", AT);
        at.visit("value", kind);
        at.visit("owner", selectedOwner);
        if (!"NEW".equals(kind)) {
            String mappedName = "INVOKE".equals(kind)
                ? mappings.mapMethodName(operationOwner, selectedName, operationDescriptor)
                : mappings.mapFieldName(operationOwner, selectedName, operationDescriptor);
            at.visit("name", mappedName);
        }
        if (all) at.visit("all", Boolean.TRUE);
        else at.visit("ordinal", Integer.valueOf(ordinal));
        at.visitEnd();
    }

    private static String redirectDescriptor(
        String handlerDescriptor,
        String owner,
        String kind,
        boolean staticTarget) {
        Type handler = Type.getMethodType(handlerDescriptor);
        Type[] arguments = handler.getArgumentTypes();
        boolean operationStatic = staticTarget || !beginsWithOwner(arguments, 0, owner);
        if ("NEW".equals(kind)) {
            if (staticTarget) {
                throw new IllegalArgumentException("@Redirect NEW cannot use staticTarget");
            }
            Type result = handler.getReturnType();
            if (result.getSort() != Type.OBJECT
                || !owner.equals(result.getInternalName())) {
                throw new IllegalArgumentException(
                    "@Redirect NEW handler must return exactly its selected owner");
            }
            return Type.getMethodDescriptor(Type.VOID_TYPE, arguments);
        }
        if ("INVOKE".equals(kind)) {
            int start = operationStatic ? 0 : 1;
            return Type.getMethodDescriptor(
                handler.getReturnType(), Arrays.copyOfRange(arguments, start, arguments.length));
        }
        if ("FIELD_GET".equals(kind)) {
            if (Type.VOID_TYPE.equals(handler.getReturnType())
                || arguments.length != (operationStatic ? 0 : 1)) {
                throw new IllegalArgumentException("invalid @Redirect FIELD_GET handler descriptor "
                    + handlerDescriptor);
            }
            return handler.getReturnType().getDescriptor();
        }
        if (!Type.VOID_TYPE.equals(handler.getReturnType())
            || arguments.length != (operationStatic ? 1 : 2)) {
            throw new IllegalArgumentException("invalid @Redirect FIELD_SET handler descriptor "
                + handlerDescriptor);
        }
        return arguments[arguments.length - 1].getDescriptor();
    }

    /** Identity of a handler method in {@link #remap}'s {@code staticHandlers}. */
    static String handlerKey(String classInternalName, String handlerName, String handlerDescriptor) {
        return classInternalName + '.' + handlerName + handlerDescriptor;
    }

    /** Rejects @Inject, @Replace, or @ModifyReturn handlers whose own shape is invalid. */
    static void requireHandlerShape(String operation, int access, String handlerDescriptor) {
        requireStatic(access, "INJECT".equals(operation) ? "@Inject"
            : "REPLACE".equals(operation) ? "@Replace" : "@ModifyReturn");
        Type handler = Type.getMethodType(handlerDescriptor);
        Type result = handler.getReturnType();
        if ("INJECT".equals(operation) && !Type.VOID_TYPE.equals(result)) {
            throw new IllegalArgumentException("mcREPL @Inject handler must return void");
        }
        if ("MODIFY_RETURN".equals(operation)) {
            if (Type.VOID_TYPE.equals(result)) {
                throw new IllegalArgumentException(
                    "mcREPL @ModifyReturn handler must return a value");
            }
            Type[] arguments = handler.getArgumentTypes();
            if (arguments.length == 0 || !result.equals(arguments[0])) {
                throw new IllegalArgumentException(
                    "mcREPL @ModifyReturn handler must receive its return type first");
            }
        }
    }

    /** Whether the handler's first target-side parameter could be an instance target's receiver. */
    static boolean mayTargetInstance(String operation, String handlerDescriptor, String owner) {
        return beginsWithOwner(
            Type.getArgumentTypes(handlerDescriptor), leadingArguments(operation), owner);
    }

    /** Target descriptor implied by a handler, with or without its leading receiver. */
    static String targetDescriptor(String operation, String handlerDescriptor, boolean instance) {
        Type handler = Type.getMethodType(handlerDescriptor);
        Type[] arguments = handler.getArgumentTypes();
        int start = leadingArguments(operation) + (instance ? 1 : 0);
        return Type.getMethodDescriptor(
            handler.getReturnType(), Arrays.copyOfRange(arguments, start, arguments.length));
    }

    private static int leadingArguments(String operation) {
        return "MODIFY_RETURN".equals(operation) ? 1 : 0;
    }

    private static boolean beginsWithOwner(Type[] arguments, int index, String owner) {
        return arguments.length > index
            && arguments[index].getSort() == Type.OBJECT
            && owner.equals(arguments[index].getInternalName());
    }

    private static void requireStatic(int access, String operation) {
        if ((access & Opcodes.ACC_STATIC) == 0) {
            throw new IllegalArgumentException("mcREPL " + operation + " handler must be static");
        }
    }
}
