package dev.mcrepl.universal;

import dev.mcrepl.api.mixin.Mixin;
import dev.mcrepl.api.mixin.ModifyReturn;
import dev.mcrepl.api.mixin.Replace;
import dev.mcrepl.universal.fixture.RicherMixinTarget;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Proves exact non-void replacement and return modification without boxed dispatch. */
public final class LateMixinOperationFixture {
    private static final String BINARY_NAME =
        "dev.mcrepl.universal.fixture.RicherMixinTarget";
    private static final String RESOURCE =
        "/dev/mcrepl/universal/fixture/RicherMixinTarget.class";

    private LateMixinOperationFixture() {}

    public static void main(String[] arguments) throws Throwable {
        verifyCompileValidator();
        byte[] originalBytes = resourceBytes();
        Class<?> original = RicherMixinTarget.class;
        Method value = original.getDeclaredMethod("value", Integer.TYPE);
        Method replaced = original.getDeclaredMethod("replaced", Integer.TYPE);
        Method staticValue = original.getDeclaredMethod("staticValue", Long.TYPE);
        Method replace = original.getDeclaredMethod("replace", original, Integer.TYPE);
        Method modify = original.getDeclaredMethod(
            "modify", Integer.TYPE, original, Integer.TYPE);
        Method modifyStatic = original.getDeclaredMethod(
            "modifyStatic", Long.TYPE, Long.TYPE);

        Class<?> hookType = Class.forName("dev.mcrepl.universal.LateMixinManager$Hook");
        java.lang.reflect.Constructor<?> hookConstructor = hookType.getDeclaredConstructor(
            Integer.TYPE, Class.class, Class.class, Method.class, Method.class,
            String.class, String.class);
        hookConstructor.setAccessible(true);
        Object replacement = hookConstructor.newInstance(
            Integer.valueOf(9201), original, original, replaced, replace, "REPLACE", "");
        Object modifyInstance = hookConstructor.newInstance(
            Integer.valueOf(9202), original, original, value, modify, "MODIFY_RETURN", "TAIL");
        Object modifyStaticReturn = hookConstructor.newInstance(
            Integer.valueOf(9203), original, original, staticValue, modifyStatic,
            "MODIFY_RETURN", "TAIL");

        Method transform = LateMixinManager.class.getDeclaredMethod(
            "transform", byte[].class, java.util.List.class);
        transform.setAccessible(true);
        byte[] transformed = (byte[]) transform.invoke(
            null, originalBytes,
            Arrays.asList(replacement, modifyInstance, modifyStaticReturn));
        verifyCallSites(transformed);

        ByteLoader loader = new ByteLoader(transformed);
        Class<?> target = Class.forName(BINARY_NAME, true, loader);
        LateMixinDispatcher dispatcher = new LateMixinDispatcher();
        dispatcher.installRendezvous();
        dispatcher.register(
            9201,
            target.getDeclaredMethod("replace", target, Integer.TYPE),
            LateMixinDispatcher.FailureMode.PROPAGATE);
        dispatcher.register(
            9202,
            target.getDeclaredMethod("modify", Integer.TYPE, target, Integer.TYPE),
            LateMixinDispatcher.FailureMode.IDENTITY);
        dispatcher.register(
            9203,
            target.getDeclaredMethod("modifyStatic", Long.TYPE, Long.TYPE),
            LateMixinDispatcher.FailureMode.IDENTITY);

        Object instance = target.getDeclaredConstructor().newInstance();
        check(((Integer) target.getDeclaredMethod("value", Integer.TYPE)
            .invoke(instance, Integer.valueOf(2))).intValue() == 12,
            "instance return is modified");
        check(((Integer) target.getDeclaredMethod("value", Integer.TYPE)
            .invoke(instance, Integer.valueOf(-3))).intValue() == 9,
            "every normal return is modified");
        check(((Long) target.getDeclaredMethod("staticValue", Long.TYPE)
            .invoke(null, Long.valueOf(4L))).longValue() == 13L,
            "static long return is modified without boxing in transformed code");
        check(((Integer) target.getDeclaredMethod("replaced", Integer.TYPE)
            .invoke(instance, Integer.valueOf(1))).intValue() == 101,
            "whole method body is replaced");

        dispatcher.unregister(9202);
        check(((Integer) target.getDeclaredMethod("value", Integer.TYPE)
            .invoke(instance, Integer.valueOf(2))).intValue() == 4,
            "severed return modifier preserves the original result");
        dispatcher.unregister(9201);
        try {
            target.getDeclaredMethod("replaced", Integer.TYPE)
                .invoke(instance, Integer.valueOf(1));
            throw new AssertionError("severed replacement fabricated a result");
        } catch (InvocationTargetException expected) {
            check(expected.getCause() instanceof IllegalStateException,
                "severed replacement fails rather than fabricating a value");
        }
        dispatcher.close();
        System.out.println("PASS: exact @Replace and @ModifyReturn operations");
    }

    private static void verifyCompileValidator() throws Exception {
        String resource = '/' + Definition.class.getName().replace('.', '/') + ".class";
        Map<String, byte[]> definitions = new LinkedHashMap<String, byte[]>();
        definitions.put(Definition.class.getName(), readResource(resource));
        File classes = new File(LateMixinOperationFixture.class.getProtectionDomain()
            .getCodeSource().getLocation().toURI());
        MixinCompileValidator.validate(definitions, Collections.singletonList(classes));
        new LateMixinManager(null).stage(Definition.class);
    }

    private static void verifyCallSites(byte[] bytes) {
        final int[] replacement = new int[1];
        final int[] modify = new int[1];
        final int[] arrays = new int[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access, final String name, String descriptor,
                String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitInvokeDynamicInsn(
                        String callName, String descriptor,
                        Handle bootstrap, Object... arguments) {
                        if (!"mcrepl$hook".equals(callName)) return;
                        if ("replaced".equals(name)) replacement[0]++;
                        if ("value".equals(name) || "staticValue".equals(name)) modify[0]++;
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        if (opcode == Opcodes.ANEWARRAY) arrays[0]++;
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        check(replacement[0] == 1, "replacement emits one exact call site");
        check(modify[0] == 3, "return modifiers emit one call site per normal return");
        check(arrays[0] == 0, "richer hooks allocate no argument arrays");
    }

    private static byte[] resourceBytes() throws Exception {
        return readResource(RESOURCE);
    }

    private static byte[] readResource(String name) throws Exception {
        InputStream input = LateMixinOperationFixture.class.getResourceAsStream(name);
        if (input == null) throw new IllegalStateException("missing fixture " + name);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            return output.toByteArray();
        } finally {
            input.close();
        }
    }

    @Mixin(RicherMixinTarget.class)
    public static final class Definition {
        private Definition() {}

        @Replace(method = "replaced")
        public static int replace(RicherMixinTarget self, int input) {
            return RicherMixinTarget.replace(self, input);
        }

        @ModifyReturn(method = "value")
        public static int modify(int original, RicherMixinTarget self, int input) {
            return RicherMixinTarget.modify(original, self, input);
        }

        @Replace(method = "staticOwner", staticTarget = true)
        public static int replaceStaticOwner(RicherMixinTarget target, int input) {
            return input + 1;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class ByteLoader extends ClassLoader {
        private final byte[] bytes;

        ByteLoader(byte[] bytes) {
            super(LateMixinOperationFixture.class.getClassLoader());
            this.bytes = bytes;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve)
            throws ClassNotFoundException {
            if (!BINARY_NAME.equals(name)) return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) loaded = defineClass(name, bytes, 0, bytes.length);
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }
    }
}
