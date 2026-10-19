package dev.mcrepl.universal;

import dev.mcrepl.api.mixin.At;
import dev.mcrepl.api.mixin.Inject;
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

/**
 * Proves exact non-void replacement, return modification, and static-target injection without
 * boxed dispatch, and the shared static/instance target resolution of compile and runtime.
 */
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
        Method touch = original.getDeclaredMethod("touch", Integer.TYPE);
        Method beforeTouch = original.getDeclaredMethod("beforeTouch", Integer.TYPE);
        Method afterTouch = original.getDeclaredMethod("afterTouch", Integer.TYPE);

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
        Object injectStaticHead = hookConstructor.newInstance(
            Integer.valueOf(9204), original, original, touch, beforeTouch, "INJECT", "HEAD");
        Object injectStaticTail = hookConstructor.newInstance(
            Integer.valueOf(9205), original, original, touch, afterTouch, "INJECT", "TAIL");

        Method transform = LateMixinManager.class.getDeclaredMethod(
            "transform", byte[].class, java.util.List.class);
        transform.setAccessible(true);
        byte[] transformed = (byte[]) transform.invoke(
            null, originalBytes,
            Arrays.asList(replacement, modifyInstance, modifyStaticReturn,
                injectStaticHead, injectStaticTail));
        verifyCallSites(transformed);

        ByteLoader loader = new ByteLoader(transformed);
        Class<?> target = Class.forName(BINARY_NAME, true, loader);
        LateMixinDispatcher dispatcher = new LateMixinDispatcher();
        dispatcher.installRendezvous();
        dispatcher.register(
            9201, "fixture",
            target.getDeclaredMethod("replace", target, Integer.TYPE),
            LateMixinDispatcher.FailureMode.PROPAGATE);
        dispatcher.register(
            9202, "fixture",
            target.getDeclaredMethod("modify", Integer.TYPE, target, Integer.TYPE),
            LateMixinDispatcher.FailureMode.IDENTITY);
        dispatcher.register(
            9203, "fixture",
            target.getDeclaredMethod("modifyStatic", Long.TYPE, Long.TYPE),
            LateMixinDispatcher.FailureMode.IDENTITY);
        dispatcher.register(
            9204, "fixture",
            target.getDeclaredMethod("beforeTouch", Integer.TYPE),
            LateMixinDispatcher.FailureMode.SWALLOW);
        dispatcher.register(
            9205, "fixture",
            target.getDeclaredMethod("afterTouch", Integer.TYPE),
            LateMixinDispatcher.FailureMode.SWALLOW);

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
        Method touched = target.getDeclaredMethod("touch", Integer.TYPE);
        touched.invoke(null, Integer.valueOf(3));
        check(target.getField("touches").getInt(null) == 313,
            "static target receives HEAD and captured TAIL injections");
        touched.invoke(null, Integer.valueOf(-1));
        check(target.getField("touches").getInt(null) == 212,
            "static TAIL injection runs at every normal return");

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
        MixinCompileValidator.Validation established = validate(Definition.class);
        check(established.mixinApi == ExecutionRequirements.BASELINE_MIXIN_API_VERSION
                && established.staticHandlers.isEmpty(),
            "established operations keep the baseline Mixin API requirement");
        MixinCompileValidator.Validation inferredReplace =
            validate(InferredStaticReplaceDefinition.class);
        check(inferredReplace.mixinApi == ExecutionRequirements.BASELINE_MIXIN_API_VERSION,
            "an inferred static @Replace target also resolves on baseline runtimes");
        check(inferredReplace.staticHandlers.equals(Collections.singleton(
                MixinSelectorRemapper.handlerKey(
                    InferredStaticReplaceDefinition.class.getName().replace('.', '/'),
                    "replaceStaticOwner",
                    "(Ldev/mcrepl/universal/fixture/RicherMixinTarget;I)I"))),
            "compile validation reports the inferred owner-leading static target");
        check(validate(InferredStaticDefinition.class).mixinApi == 7,
            "a static @Inject target requires Mixin API 7");
        check(validate(PreferenceDefinition.class).mixinApi == 7,
            "preferring the instance form over a matching static one requires Mixin API 7");
        new LateMixinManager(null).stage(Definition.class);
        new LateMixinManager(null).stage(InferredStaticReplaceDefinition.class);
        new LateMixinManager(null).stage(InferredStaticDefinition.class);
        new LateMixinManager(null).stage(PreferenceDefinition.class);

        Method resolve = LateMixinManager.class.getDeclaredMethod("resolveTarget",
            Class.class, Method.class, String.class, Integer.TYPE, Boolean.TYPE, Boolean.TYPE);
        resolve.setAccessible(true);
        Method inferred = (Method) resolve.invoke(null, RicherMixinTarget.class,
            InferredStaticReplaceDefinition.class.getDeclaredMethod(
                "replaceStaticOwner", RicherMixinTarget.class, Integer.TYPE),
            "staticOwner", Integer.valueOf(0), Boolean.FALSE, Boolean.FALSE);
        check(java.lang.reflect.Modifier.isStatic(inferred.getModifiers()),
            "runtime infers the only static owner-leading target without staticTarget");
        Method preferred = (Method) resolve.invoke(null, RicherMixinTarget.class,
            PreferenceDefinition.class.getDeclaredMethod(
                "replaceInstance", RicherMixinTarget.class, Integer.TYPE),
            "preferred", Integer.valueOf(0), Boolean.FALSE, Boolean.FALSE);
        check(!java.lang.reflect.Modifier.isStatic(preferred.getModifiers()),
            "runtime prefers the instance target when both forms exist");
        Method selected = (Method) resolve.invoke(null, RicherMixinTarget.class,
            PreferenceDefinition.class.getDeclaredMethod(
                "modifyStatic", Integer.TYPE, RicherMixinTarget.class, Integer.TYPE),
            "preferred", Integer.valueOf(1), Boolean.TRUE, Boolean.TRUE);
        check(java.lang.reflect.Modifier.isStatic(selected.getModifiers()),
            "staticTarget selects the static form when both exist");
    }

    private static MixinCompileValidator.Validation validate(Class<?> definition)
        throws Exception {
        Map<String, byte[]> definitions = new LinkedHashMap<String, byte[]>();
        definitions.put(definition.getName(),
            readResource('/' + definition.getName().replace('.', '/') + ".class"));
        File classes = new File(LateMixinOperationFixture.class.getProtectionDomain()
            .getCodeSource().getLocation().toURI());
        return MixinCompileValidator.validate(definitions, Collections.singletonList(classes));
    }

    private static void verifyCallSites(byte[] bytes) {
        final int[] replacement = new int[1];
        final int[] modify = new int[1];
        final int[] inject = new int[1];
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
                        if ("touch".equals(name)) inject[0]++;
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
        check(inject[0] == 3, "static HEAD and per-return TAIL injections emit typed call sites");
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

    @Mixin(RicherMixinTarget.class)
    public static final class InferredStaticReplaceDefinition {
        private InferredStaticReplaceDefinition() {}

        @Replace(method = "staticOwner")
        public static int replaceStaticOwner(RicherMixinTarget target, int input) {
            return input + 1;
        }
    }

    @Mixin(RicherMixinTarget.class)
    public static final class InferredStaticDefinition {
        private InferredStaticDefinition() {}

        @Inject(method = "touch", at = @At("HEAD"))
        public static void beforeTouch(int input) {
            RicherMixinTarget.beforeTouch(input);
        }

        @Inject(method = "touch", at = @At("TAIL"))
        public static void afterTouch(int input) {
            RicherMixinTarget.afterTouch(input);
        }
    }

    @Mixin(RicherMixinTarget.class)
    public static final class PreferenceDefinition {
        private PreferenceDefinition() {}

        @Replace(method = "preferred")
        public static int replaceInstance(RicherMixinTarget self, int input) {
            return input + 1;
        }

        @ModifyReturn(method = "preferred", staticTarget = true)
        public static int modifyStatic(int original, RicherMixinTarget target, int input) {
            return original - 1;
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
