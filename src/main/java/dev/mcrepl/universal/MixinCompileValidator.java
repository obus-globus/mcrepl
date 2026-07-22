package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
    private static final String AT = "Ldev/mcrepl/api/mixin/At;";

    private MixinCompileValidator() {}

    static void validate(Map<String, byte[]> classes, List<File> classpath) throws Exception {
        for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
            Definition definition = readDefinition(entry.getKey(), entry.getValue());
            if (definition == null) continue;
            if (definition.hooks.isEmpty()) {
                throw new IllegalArgumentException(entry.getKey() + " declares @Mixin but no @Inject handlers");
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
                String name,
                final String descriptor,
                String signature,
                String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        if (!INJECT.equals(annotation)) return null;
                        final Hook hook = new Hook(access, descriptor);
                        definition.hooks.add(hook);
                        return new AnnotationVisitor(Opcodes.ASM9) {
                            @Override
                            public void visit(String name, Object value) {
                                if ("method".equals(name) && value instanceof String) {
                                    hook.method = (String) value;
                                }
                            }

                            @Override
                            public AnnotationVisitor visitAnnotation(String name, String descriptor) {
                                if (!"at".equals(name) || !AT.equals(descriptor)) return null;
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
        for (Hook hook : definition.hooks) {
            if (hook.method == null || hook.method.isEmpty()) {
                throw new IllegalArgumentException(className + " has @Inject without a method selector");
            }
            if (!"HEAD".equals(hook.at) && !"TAIL".equals(hook.at)) {
                throw new IllegalArgumentException(className + " uses unsupported @At(" + hook.at + ")");
            }
            hook.targetDescriptor = MixinSelectorRemapper.targetDescriptor(
                hook.handlerDescriptor, definition.targetOwner, hook.access);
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
                    if ((access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                        throw new IllegalArgumentException("initial mcREPL @Inject requires a concrete instance method: "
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
        final int access;
        final String handlerDescriptor;
        String method;
        String at;
        String targetDescriptor;

        Hook(int access, String handlerDescriptor) {
            this.access = access;
            this.handlerDescriptor = handlerDescriptor;
        }
    }
}
