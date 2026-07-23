package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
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
    private static final String MIXIN = "Ldev/mcrepl/api/mixin/Mixin;";
    private static final String INJECT = "Ldev/mcrepl/api/mixin/Inject;";
    private static final String REPLACE = "Ldev/mcrepl/api/mixin/Replace;";
    private static final String MODIFY_RETURN = "Ldev/mcrepl/api/mixin/ModifyReturn;";
    private static final String AT = "Ldev/mcrepl/api/mixin/At;";

    private MixinCompileValidator() {}

    static void validate(Map<String, byte[]> classes, List<File> classpath) throws Exception {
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
            for (Hook hook : definition.hooks) validateTarget(target, definition.targetOwner, hook);
        }
    }

    private static Definition readDefinition(final String className, byte[] bytes) {
        final Definition definition = new Definition();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (!MIXIN.equals(descriptor)) return null;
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
                        String operation = INJECT.equals(annotation) ? "INJECT"
                            : REPLACE.equals(annotation) ? "REPLACE"
                            : MODIFY_RETURN.equals(annotation) ? "MODIFY_RETURN"
                            : null;
                        if (operation == null) return null;
                        final Hook hook = new Hook(name, access, descriptor, operation);
                        definition.hooks.add(hook);
                        return new AnnotationVisitor(Opcodes.ASM9) {
                            @Override
                            public void visit(String name, Object value) {
                                if ("method".equals(name) && value instanceof String) {
                                    hook.method = (String) value;
                                } else if ("staticTarget".equals(name)
                                    && value instanceof Boolean) {
                                    hook.staticTarget = ((Boolean) value).booleanValue();
                                }
                            }

                            @Override
                            public AnnotationVisitor visitAnnotation(String name, String descriptor) {
                                if (!"INJECT".equals(hook.operation)
                                    || !"at".equals(name) || !AT.equals(descriptor)) return null;
                                return new AnnotationVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visit(String name, Object value) {
                                        if ("value".equals(name) && value instanceof String) {
                                            hook.at = ((String) value).trim().toUpperCase(java.util.Locale.ROOT);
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
            hook.targetDescriptor = "INJECT".equals(hook.operation)
                ? MixinSelectorRemapper.targetDescriptor(
                    hook.handlerDescriptor, definition.targetOwner, hook.access)
                : "REPLACE".equals(hook.operation)
                    ? MixinSelectorRemapper.replaceTargetDescriptor(
                        hook.handlerDescriptor, definition.targetOwner,
                        hook.access, hook.staticTarget)
                    : MixinSelectorRemapper.modifyReturnTargetDescriptor(
                        hook.handlerDescriptor, definition.targetOwner,
                        hook.access, hook.staticTarget);
            hook.targetStatic = inferredStatic(hook, definition.targetOwner);
        }
        return definition;
    }

    private static void validateTarget(byte[] bytes, String owner, final Hook hook) {
        final int[] matches = new int[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                if (hook.method.equals(name) && hook.targetDescriptor.equals(descriptor)) {
                    if ("INJECT".equals(hook.operation)
                        && (access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                        throw new IllegalArgumentException("initial mcREPL @Inject requires a concrete instance method: "
                            + hook.method + hook.targetDescriptor);
                    }
                    if (!"INJECT".equals(hook.operation)
                        && (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                        throw new IllegalArgumentException(hook.operation
                            + " requires a concrete target method: "
                            + hook.method + hook.targetDescriptor);
                    }
                    if (!"INJECT".equals(hook.operation)
                        && ((access & Opcodes.ACC_STATIC) != 0) != hook.targetStatic) {
                        throw new IllegalArgumentException(hook.operation
                            + " target staticness does not match its handler: "
                            + hook.method + hook.targetDescriptor);
                    }
                    matches[0]++;
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (matches[0] != 1) {
            throw new IllegalArgumentException("@Mixin target method is absent: " + owner.replace('/', '.')
                + '#' + hook.method + hook.targetDescriptor);
        }
    }

    private static boolean inferredStatic(Hook hook, String owner) {
        if ("INJECT".equals(hook.operation)) return false;
        if (hook.staticTarget) return true;
        Type[] arguments = Type.getArgumentTypes(hook.handlerDescriptor);
        int receiver = "MODIFY_RETURN".equals(hook.operation) ? 1 : 0;
        return arguments.length <= receiver
            || arguments[receiver].getSort() != Type.OBJECT
            || !owner.equals(arguments[receiver].getInternalName());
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
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            return output.toByteArray();
        } finally {
            input.close();
        }
    }

    private static final class Definition {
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
        String at;
        boolean staticTarget;
        boolean targetStatic;
        String targetDescriptor;

        Hook(String handlerName, int access, String handlerDescriptor, String operation) {
            this.handlerName = handlerName;
            this.access = access;
            this.handlerDescriptor = handlerDescriptor;
            this.operation = operation;
        }
    }
}
