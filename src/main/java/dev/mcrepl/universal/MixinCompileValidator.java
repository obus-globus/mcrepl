package dev.mcrepl.universal;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Launchless exact-method validation for the initial post-load-safe Mixin subset. */
final class MixinCompileValidator {
    private MixinCompileValidator() {}

    /** Validates every definition against the compile classpath. */
    static Validation validate(Map<String, byte[]> classes, List<File> classpath) throws Exception {
        Set<String> staticHandlers = new HashSet<String>();
        int mixinApi = ExecutionRequirements.BASELINE_MIXIN_API_VERSION;
        for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
            Definition definition = readDefinition(entry.getKey(), entry.getValue());
            if (definition == null) continue;
            if (definition.hooks.isEmpty()) {
                throw new IllegalArgumentException(
                    entry.getKey() + " declares @Mixin but no mcREPL Mixin handlers");
            }
            byte[] target = findClass(definition.targetOwner, classpath);
            if (target == null) {
                throw new IllegalArgumentException("@Mixin target is absent from compile classpath: "
                    + definition.targetOwner.replace('/', '.'));
            }
            for (Hook hook : definition.hooks) {
                validateTarget(target, definition.targetOwner, hook);
                if (hook.instanceDescriptor != null && hook.targetStatic) {
                    staticHandlers.add(MixinSelectorRemapper.handlerKey(
                        definition.className, hook.handlerName, hook.handlerDescriptor));
                }
                // API 7 added static @Inject targets and the instance preference that resolves a
                // selector matching both forms, which older runtimes reject as ambiguous.
                if ("INJECT".equals(hook.operation) ? hook.targetStatic : hook.bothForms) {
                    mixinApi = 7;
                }
            }
        }
        return new Validation(staticHandlers, mixinApi);
    }

    static final class Validation {
        /**
         * {@link MixinSelectorRemapper#handlerKey Keys} of handlers that resolved to a static
         * target although their first target-argument is the target class itself.
         */
        final Set<String> staticHandlers;
        /** Oldest Mixin API capability that resolves and runs every validated hook. */
        final int mixinApi;

        Validation(Set<String> staticHandlers, int mixinApi) {
            this.staticHandlers = staticHandlers;
            this.mixinApi = mixinApi;
        }
    }

    private static Definition readDefinition(final String className, byte[] bytes) {
        final Definition definition = new Definition();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visit(
                int version,
                int access,
                String name,
                String signature,
                String superName,
                String[] interfaces) {
                definition.className = name;
            }

            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (!MixinAnnotations.MIXIN.equals(descriptor)) return null;
                definition.mixin = true;
                return new AnnotationVisitor(Opcodes.ASM9) {
                    @Override
                    public void visit(String name, Object value) {
                        if ("value".equals(name) && value instanceof Type) {
                            Type type = (Type) value;
                            if (type.getSort() == Type.OBJECT) definition.targetOwner = type.getInternalName();
                        }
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
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        String operation = MixinAnnotations.operation(annotation);
                        if (operation == null) return null;
                        final Hook hook = new Hook(name, access, descriptor, operation);
                        definition.hooks.add(hook);
                        return new AnnotationVisitor(Opcodes.ASM9) {
                            @Override
                            public void visit(String name, Object value) {
                                if ("method".equals(name) && value instanceof String) {
                                    hook.method = (String) value;
                                } else if ("descriptor".equals(name)
                                    && value instanceof String) {
                                    hook.methodDescriptor = (String) value;
                                } else if ("staticTarget".equals(name)
                                    && value instanceof Boolean) {
                                    hook.staticTarget = ((Boolean) value).booleanValue();
                                }
                            }

                            @Override
                            public AnnotationVisitor visitAnnotation(String name, String descriptor) {
                                if (!"at".equals(name) || !MixinAnnotations.AT.equals(descriptor)
                                    || (!"INJECT".equals(hook.operation)
                                        && !"REDIRECT".equals(hook.operation))) return null;
                                return new AnnotationVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visit(String name, Object value) {
                                        if ("value".equals(name) && value instanceof String) {
                                            hook.at = ((String) value).trim().toUpperCase(java.util.Locale.ROOT);
                                        } else if ("owner".equals(name) && value instanceof Type) {
                                            Type owner = (Type) value;
                                            if (owner.getSort() == Type.OBJECT) {
                                                hook.selectedOwner = owner.getInternalName();
                                            }
                                        } else if ("name".equals(name) && value instanceof String) {
                                            hook.selectedName = ((String) value).trim();
                                        } else if ("ordinal".equals(name) && value instanceof Integer) {
                                            hook.selectedOrdinal = ((Integer) value).intValue();
                                        } else if ("all".equals(name) && value instanceof Boolean) {
                                            hook.selectAll = ((Boolean) value).booleanValue();
                                        }
                                    }
                                };
                            }
                        };
                    }
                };
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (!definition.mixin) return null;
        if (definition.targetOwner == null) {
            throw new IllegalArgumentException(className + " has no valid @Mixin class-literal target");
        }
        Set<String> handlers = new HashSet<String>();
        for (Hook hook : definition.hooks) {
            if (!handlers.add(hook.handlerName + hook.handlerDescriptor)) {
                throw new IllegalArgumentException(
                    className + '#' + hook.handlerName
                        + " declares more than one mcREPL Mixin operation");
            }
            if (hook.method == null || hook.method.isEmpty()) {
                throw new IllegalArgumentException(
                    className + " has a Mixin handler without a method selector");
            }
            if ("INJECT".equals(hook.operation)
                && !"HEAD".equals(hook.at) && !"TAIL".equals(hook.at)) {
                throw new IllegalArgumentException(className + " uses unsupported @At(" + hook.at + ")");
            }
            if ("REDIRECT".equals(hook.operation)) {
                prepareRedirect(className, definition.targetOwner, hook);
            } else {
                MixinSelectorRemapper.requireHandlerShape(
                    hook.operation, hook.access, hook.handlerDescriptor);
                hook.staticDescriptor = MixinSelectorRemapper.targetDescriptor(
                    hook.operation, hook.handlerDescriptor, false);
                if (!hook.staticTarget && MixinSelectorRemapper.mayTargetInstance(
                    hook.operation, hook.handlerDescriptor, definition.targetOwner)) {
                    hook.instanceDescriptor = MixinSelectorRemapper.targetDescriptor(
                        hook.operation, hook.handlerDescriptor, true);
                }
            }
        }
        return definition;
    }

    private static void prepareRedirect(String className, String targetOwner, Hook hook) {
        if ((hook.access & Opcodes.ACC_STATIC) == 0) {
            throw new IllegalArgumentException(
                className + '#' + hook.handlerName + " @Redirect handler must be static");
        }
        if (hook.methodDescriptor == null) {
            throw new IllegalArgumentException(
                className + '#' + hook.handlerName + " has no target method descriptor");
        }
        try {
            Type.getMethodType(hook.methodDescriptor);
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException(
                className + '#' + hook.handlerName + " has an invalid target method descriptor "
                    + hook.methodDescriptor, malformed);
        }
        hook.targetDescriptor = hook.methodDescriptor;
        if (!"INVOKE".equals(hook.at)
            && !"FIELD_GET".equals(hook.at)
            && !"FIELD_SET".equals(hook.at)
            && !"NEW".equals(hook.at)) {
            throw new IllegalArgumentException(
                className + " uses unsupported @Redirect @At(" + hook.at + ")");
        }
        if (hook.selectedOwner == null
            || (!"NEW".equals(hook.at)
                && (hook.selectedName == null || hook.selectedName.isEmpty()))) {
            throw new IllegalArgumentException(
                className + '#' + hook.handlerName + " has an incomplete @Redirect selector");
        }
        if ("NEW".equals(hook.at)) {
            if (hook.selectedName != null && !hook.selectedName.isEmpty()
                && !"<init>".equals(hook.selectedName)) {
                throw new IllegalArgumentException(
                    className + '#' + hook.handlerName
                        + " must omit @At(name) for NEW or use <init>");
            }
            hook.selectedName = "<init>";
        }
        if ("INVOKE".equals(hook.at) && "<init>".equals(hook.selectedName)) {
            throw new IllegalArgumentException(
                "constructor redirection requires the not-yet-supported NEW operation");
        }
        if (hook.selectAll == (hook.selectedOrdinal >= 0)) {
            throw new IllegalArgumentException(
                className + '#' + hook.handlerName
                    + " must select exactly one of ordinal>=0 or all=true");
        }
        Type handler = Type.getMethodType(hook.handlerDescriptor);
        Type[] arguments = handler.getArgumentTypes();
        hook.operationStatic = hook.staticTarget
            || arguments.length == 0
            || arguments[0].getSort() != Type.OBJECT
            || !hook.selectedOwner.equals(arguments[0].getInternalName());
        if ("NEW".equals(hook.at)) {
            if (hook.staticTarget) {
                throw new IllegalArgumentException("@Redirect NEW cannot use staticTarget");
            }
            Type result = handler.getReturnType();
            if (result.getSort() != Type.OBJECT
                || !hook.selectedOwner.equals(result.getInternalName())) {
                throw new IllegalArgumentException(
                    className + '#' + hook.handlerName
                        + " must return exactly the constructed type");
            }
            hook.selectedDescriptor =
                Type.getMethodDescriptor(Type.VOID_TYPE, arguments);
            hook.operationStatic = true;
        } else if ("INVOKE".equals(hook.at)) {
            int start = hook.operationStatic ? 0 : 1;
            hook.selectedDescriptor = Type.getMethodDescriptor(
                handler.getReturnType(),
                java.util.Arrays.copyOfRange(arguments, start, arguments.length));
        } else if ("FIELD_GET".equals(hook.at)) {
            if (Type.VOID_TYPE.equals(handler.getReturnType())
                || arguments.length != (hook.operationStatic ? 0 : 1)) {
                throw new IllegalArgumentException(
                    className + '#' + hook.handlerName
                        + " has an invalid FIELD_GET handler descriptor");
            }
            hook.selectedDescriptor = handler.getReturnType().getDescriptor();
        } else {
            if (!Type.VOID_TYPE.equals(handler.getReturnType())
                || arguments.length != (hook.operationStatic ? 1 : 2)) {
                throw new IllegalArgumentException(
                    className + '#' + hook.handlerName
                        + " has an invalid FIELD_SET handler descriptor");
            }
            hook.selectedDescriptor = arguments[arguments.length - 1].getDescriptor();
        }
    }

    private static void validateTarget(byte[] bytes, String owner, final Hook hook) {
        final int[] matches = new int[1];
        final int[] selectedOperations = new int[1];
        final List<RedirectScanner.Allocation> allocationMatches =
            new ArrayList<RedirectScanner.Allocation>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                if (!hook.method.equals(name)) return null;
                boolean isStatic = (access & Opcodes.ACC_STATIC) != 0;
                boolean selected = "REDIRECT".equals(hook.operation)
                    ? hook.targetDescriptor.equals(descriptor)
                    : isStatic ? hook.staticDescriptor.equals(descriptor)
                        : descriptor.equals(hook.instanceDescriptor);
                if (selected) {
                    // Without staticTarget an owner-leading handler prefers the instance method.
                    hook.bothForms = matches[0] > 0 && !"REDIRECT".equals(hook.operation);
                    if (matches[0]++ == 0 || !isStatic) {
                        hook.targetDescriptor = descriptor;
                        hook.targetStatic = isStatic;
                        hook.targetAccess = access;
                    }
                    if ("REDIRECT".equals(hook.operation)) {
                        return new RedirectScanner() {
                            @Override
                            void operation(
                                int opcode,
                                String selectedOwner,
                                String selectedName,
                                String selectedDescriptor) {
                                if (hook.selectedOwner.equals(selectedOwner)
                                    && hook.selectedName.equals(selectedName)
                                    && hook.selectedDescriptor.equals(selectedDescriptor)
                                    && performs(hook.at, hook.operationStatic, opcode)) {
                                    selectedOperations[0]++;
                                }
                            }

                            @Override
                            void constructed(Allocation allocation, String constructorDescriptor) {
                                if ("NEW".equals(hook.at)
                                    && hook.selectedOwner.equals(allocation.owner)
                                    && hook.selectedDescriptor.equals(constructorDescriptor)) {
                                    selectedOperations[0]++;
                                    allocationMatches.add(allocation);
                                }
                            }
                        };
                    }
                }
                return null;
            }
        }, "REDIRECT".equals(hook.operation)
            ? ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES
            : ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (matches[0] == 0) {
            throw new IllegalArgumentException("@Mixin target method is absent: " + owner.replace('/', '.')
                + '#' + hook.method + (hook.targetDescriptor != null ? hook.targetDescriptor
                    : hook.instanceDescriptor == null ? "static " + hook.staticDescriptor
                    : hook.instanceDescriptor + " or static " + hook.staticDescriptor));
        }
        if ((hook.targetAccess & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
            throw new IllegalArgumentException(hook.operation
                + " requires a concrete target method: " + hook.method + hook.targetDescriptor);
        }
        if ("REDIRECT".equals(hook.operation)) {
            if (selectedOperations[0] == 0) {
                throw new IllegalArgumentException("@Redirect selector matched no instruction: "
                    + hook.selectedOwner + '.' + hook.selectedName + hook.selectedDescriptor);
            }
            if (!hook.selectAll && hook.selectedOrdinal >= selectedOperations[0]) {
                throw new IllegalArgumentException("@Redirect ordinal " + hook.selectedOrdinal
                    + " is outside " + selectedOperations[0] + " exact matches");
            }
            if ("NEW".equals(hook.at)) {
                java.util.Collections.sort(
                    allocationMatches,
                    new java.util.Comparator<RedirectScanner.Allocation>() {
                        @Override
                        public int compare(
                            RedirectScanner.Allocation left, RedirectScanner.Allocation right) {
                            return left.ownerOrdinal - right.ownerOrdinal;
                        }
                    });
                for (int ordinal = 0; ordinal < allocationMatches.size(); ordinal++) {
                    if (!hook.selectAll && hook.selectedOrdinal != ordinal) continue;
                    if (!allocationMatches.get(ordinal).canonical) {
                        throw new IllegalArgumentException(
                            "@Redirect NEW requires an immediately duplicated canonical allocation");
                    }
                }
            }
        }
    }

    private static byte[] findClass(String internalName, List<File> classpath) throws Exception {
        String relative = internalName + ".class";
        for (File entry : classpath) {
            if (entry.isDirectory()) {
                File classFile = new File(entry, relative.replace('/', File.separatorChar));
                if (classFile.isFile()) return read(new FileInputStream(classFile));
            } else if (entry.isFile()) {
                JarFile jar;
                try {
                    jar = new JarFile(entry);
                } catch (java.util.zip.ZipException notJar) {
                    continue;
                }
                try {
                    JarEntry candidate = jar.getJarEntry(relative);
                    if (candidate != null) return read(jar.getInputStream(candidate));
                } finally {
                    jar.close();
                }
            }
        }
        return null;
    }

    private static byte[] read(InputStream input) throws Exception {
        try {
            return Streams.readAll(input);
        } finally {
            input.close();
        }
    }

    private static final class Definition {
        String className;
        boolean mixin;
        String targetOwner;
        final List<Hook> hooks = new ArrayList<Hook>();
    }

    private static final class Hook {
        final String handlerName;
        final int access;
        final String handlerDescriptor;
        final String operation;
        String method;
        String methodDescriptor;
        String at;
        boolean staticTarget;
        /** Static and, when the handler may carry a receiver, instance target candidates. */
        String staticDescriptor;
        String instanceDescriptor;
        /** The resolved target method; exact from the selector for @Redirect. */
        String targetDescriptor;
        boolean targetStatic;
        int targetAccess;
        /** Both the instance and the static form exist; the instance one was preferred. */
        boolean bothForms;
        /** Whether a @Redirect selects a static operation. */
        boolean operationStatic;
        String selectedOwner;
        String selectedName;
        String selectedDescriptor;
        int selectedOrdinal = -1;
        boolean selectAll;

        Hook(String handlerName, int access, String handlerDescriptor, String operation) {
            this.handlerName = handlerName;
            this.access = access;
            this.handlerDescriptor = handlerDescriptor;
            this.operation = operation;
        }
    }
}
