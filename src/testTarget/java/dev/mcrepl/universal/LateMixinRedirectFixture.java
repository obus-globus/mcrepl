package dev.mcrepl.universal;

import dev.mcrepl.api.mixin.At;
import dev.mcrepl.api.mixin.Mixin;
import dev.mcrepl.api.mixin.Redirect;
import dev.mcrepl.universal.fixture.RedirectMixinTarget;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Proves exact invocation/field redirects, occurrence selection, and typed severing. */
public final class LateMixinRedirectFixture {
    private static final String BINARY_NAME =
        "dev.mcrepl.universal.fixture.RedirectMixinTarget";
    private static final String RESOURCE =
        "/dev/mcrepl/universal/fixture/RedirectMixinTarget.class";

    private LateMixinRedirectFixture() {}

    public static void main(String[] arguments) throws Throwable {
        verifyCompileValidator();
        Class<?> original = RedirectMixinTarget.class;
        List<Plan> plans = new ArrayList<Plan>();
        plans.add(plan(
            9301, original, "invokeInstance", "(I)I", "redirectInstance",
            "INVOKE", "helper", "(I)I", false, 1, false));
        plans.add(plan(
            9302, original, "invokeStatic", "(J)J", "redirectStatic",
            "INVOKE", "staticHelper", "(J)J", true, -1, true));
        plans.add(plan(
            9307, original, "invokeStaticOwner", "(I)I", "redirectStaticOwner",
            "INVOKE", "staticOwnerHelper",
            "(Ldev/mcrepl/universal/fixture/RedirectMixinTarget;I)I",
            true, 0, false));
        plans.add(plan(
            9303, original, "getInstance", "()I", "redirectGet",
            "FIELD_GET", "value", "I", false, 0, false));
        plans.add(plan(
            9304, original, "setInstance", "(I)V", "redirectSet",
            "FIELD_SET", "value", "I", false, 0, false));
        plans.add(plan(
            9305, original, "getStatic", "()J", "redirectStaticGet",
            "FIELD_GET", "staticValue", "J", true, 0, false));
        plans.add(plan(
            9306, original, "setStatic", "(J)V", "redirectStaticSet",
            "FIELD_SET", "staticValue", "J", true, 0, false));
        plans.add(planForOwner(
            9308,
            original,
            RedirectMixinTarget.Product.class,
            "construct",
            "(I)Ldev/mcrepl/universal/fixture/RedirectMixinTarget$Product;",
            "redirectNew",
            "NEW",
            "<init>",
            "(I)V",
            true,
            0,
            false));
        plans.add(planForOwner(
            9309,
            original,
            RedirectMixinTarget.Product.class,
            "constructNested",
            "(I)Ldev/mcrepl/universal/fixture/RedirectMixinTarget$Product;",
            "redirectNew",
            "NEW",
            "<init>",
            "(I)V",
            true,
            0,
            false));
        plans.add(planForOwner(
            9310,
            original,
            RedirectMixinTarget.Product.class,
            "constructAll",
            "(II)I",
            "redirectNew",
            "NEW",
            "<init>",
            "(I)V",
            true,
            -1,
            true));

        verifyMalformedAllocationFails(resourceBytes(), plans);
        byte[] transformed = transform(resourceBytes(), plans);
        verifyShape(transformed);
        ByteLoader loader = new ByteLoader(transformed);
        Class<?> target = Class.forName(BINARY_NAME, true, loader);
        LateMixinDispatcher dispatcher = new LateMixinDispatcher();
        dispatcher.installRendezvous();
        for (Plan plan : plans) {
            Class<?>[] parameters = plan.handler.getParameterTypes().clone();
            for (int index = 0; index < parameters.length; index++) {
                if (parameters[index] == original) parameters[index] = target;
            }
            Method handler = target.getDeclaredMethod(
                plan.handler.getName(), parameters);
            dispatcher.register(
                plan.id, "fixture", handler, LateMixinDispatcher.FailureMode.PROPAGATE);
        }

        Object instance = target.getDeclaredConstructor().newInstance();
        check(((Integer) target.getDeclaredMethod("invokeInstance", Integer.TYPE)
            .invoke(instance, Integer.valueOf(2))).intValue() == 33,
            "ordinal selects only the second exact instance invocation");
        check(((Long) target.getDeclaredMethod("invokeStatic", Long.TYPE)
            .invoke(instance, Long.valueOf(4L))).longValue() == 104L,
            "all selection redirects the exact static invocation");
        check(((Integer) target.getDeclaredMethod("invokeStaticOwner", Integer.TYPE)
            .invoke(instance, Integer.valueOf(4))).intValue() == 204,
            "staticTarget disambiguates a static owner-first invocation");
        check(((Integer) target.getDeclaredMethod("getInstance")
            .invoke(instance)).intValue() == 77,
            "instance field get is redirected");
        target.getDeclaredMethod("setInstance", Integer.TYPE)
            .invoke(instance, Integer.valueOf(9));
        check(((Integer) target.getDeclaredMethod("rawInstance")
            .invoke(instance)).intValue() == 14,
            "instance field set is redirected");
        check(((Long) target.getDeclaredMethod("getStatic")
            .invoke(null)).longValue() == 88L,
            "static field get is redirected");
        target.getDeclaredMethod("setStatic", Long.TYPE).invoke(null, Long.valueOf(20L));
        check(((Long) target.getDeclaredMethod("rawStatic")
            .invoke(null)).longValue() == 27L,
            "static field set is redirected");
        check(productValue(target.getDeclaredMethod("construct", Integer.TYPE)
            .invoke(instance, Integer.valueOf(2))) == 2004,
            "canonical allocation is redirected to its typed factory");
        check(productValue(target.getDeclaredMethod("constructNested", Integer.TYPE)
            .invoke(instance, Integer.valueOf(2))) == 2008,
            "constructor ordinal follows NEW instruction order in nested allocations");
        check(((Integer) target.getDeclaredMethod(
            "constructAll", Integer.TYPE, Integer.TYPE)
            .invoke(instance, Integer.valueOf(2), Integer.valueOf(3))).intValue() == 4010,
            "all selects every canonical matching allocation");

        dispatcher.unregister(9301);
        try {
            target.getDeclaredMethod("invokeInstance", Integer.TYPE)
                .invoke(instance, Integer.valueOf(2));
            throw new AssertionError("severed redirect silently fabricated behavior");
        } catch (InvocationTargetException expected) {
            check(expected.getCause() instanceof IllegalStateException,
                "severed redirect fails rather than fabricating an operation result");
        }
        dispatcher.unregister(9308);
        try {
            target.getDeclaredMethod("construct", Integer.TYPE)
                .invoke(instance, Integer.valueOf(2));
            throw new AssertionError("severed constructor redirect fabricated an object");
        } catch (InvocationTargetException expected) {
            check(expected.getCause() instanceof IllegalStateException,
                "severed constructor redirect fails rather than fabricating an object");
        }
        dispatcher.close();
        System.out.println("PASS: exact invocation, field, and NEW @Redirect operations");
    }

    private static Plan plan(
        int id,
        Class<?> target,
        String targetName,
        String targetDescriptor,
        String handlerName,
        String kind,
        String selectedName,
        String selectedDescriptor,
        boolean selectedStatic,
        int ordinal,
        boolean all) throws Exception {
        return planForOwner(
            id,
            target,
            target,
            targetName,
            targetDescriptor,
            handlerName,
            kind,
            selectedName,
            selectedDescriptor,
            selectedStatic,
            ordinal,
            all);
    }

    private static Plan planForOwner(
        int id,
        Class<?> target,
        Class<?> selectedOwner,
        String targetName,
        String targetDescriptor,
        String handlerName,
        String kind,
        String selectedName,
        String selectedDescriptor,
        boolean selectedStatic,
        int ordinal,
        boolean all) throws Exception {
        Method targetMethod = declared(target, targetName, targetDescriptor);
        Method handler = null;
        for (Method candidate : target.getDeclaredMethods()) {
            if (handlerName.equals(candidate.getName())) handler = candidate;
        }
        if (handler == null) throw new AssertionError("missing handler " + handlerName);
        return new Plan(
            id, targetMethod, handler, kind, Type.getInternalName(selectedOwner),
            selectedName, selectedDescriptor, selectedStatic, ordinal, all);
    }

    private static Method declared(Class<?> owner, String name, String descriptor) {
        for (Method method : owner.getDeclaredMethods()) {
            if (name.equals(method.getName())
                && descriptor.equals(Type.getMethodDescriptor(method))) return method;
        }
        throw new AssertionError("missing method " + name + descriptor);
    }

    private static byte[] transform(byte[] input, List<Plan> plans) throws Exception {
        Class<?> hook = Class.forName("dev.mcrepl.universal.LateMixinManager$Hook");
        Constructor<?> constructor = hook.getDeclaredConstructor(
            Integer.TYPE, Class.class, Class.class, Method.class, Method.class,
            String.class, String.class, String.class, String.class, String.class,
            Boolean.TYPE, Integer.TYPE, Boolean.TYPE);
        constructor.setAccessible(true);
        List<Object> hooks = new ArrayList<Object>();
        for (Plan plan : plans) {
            hooks.add(constructor.newInstance(
                Integer.valueOf(plan.id),
                RedirectMixinTarget.class,
                RedirectMixinTarget.class,
                plan.target,
                plan.handler,
                "REDIRECT",
                plan.kind,
                plan.owner,
                plan.selectedName,
                plan.selectedDescriptor,
                Boolean.valueOf(plan.selectedStatic),
                Integer.valueOf(plan.ordinal),
                Boolean.valueOf(plan.all)));
        }
        Method transform = LateMixinManager.class.getDeclaredMethod(
            "transform", byte[].class, java.util.List.class);
        transform.setAccessible(true);
        return (byte[]) transform.invoke(null, input, hooks);
    }

    private static void verifyMalformedAllocationFails(
        byte[] original,
        List<Plan> plans) throws Exception {
        Plan allocation = null;
        for (Plan plan : plans) {
            if (plan.id == 9308) allocation = plan;
        }
        if (allocation == null) throw new AssertionError("missing allocation plan");
        try {
            transform(withoutConstructDuplicate(original), Collections.singletonList(allocation));
            throw new AssertionError("non-canonical allocation redirect was accepted");
        } catch (InvocationTargetException expected) {
            check(expected.getCause() instanceof IllegalArgumentException
                    && expected.getCause().getMessage().contains("canonical allocation"),
                "non-canonical NEW flow fails before bytecode publication");
        }
    }

    private static byte[] withoutConstructDuplicate(byte[] original) {
        org.objectweb.asm.ClassWriter writer =
            new org.objectweb.asm.ClassWriter(new ClassReader(original), 0);
        new ClassReader(original).accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                MethodVisitor downstream =
                    super.visitMethod(access, name, descriptor, signature, exceptions);
                if (!"construct".equals(name)) return downstream;
                return new MethodVisitor(Opcodes.ASM9, downstream) {
                    private boolean awaitingDuplicate;

                    @Override
                    public void visitTypeInsn(int opcode, String owner) {
                        super.visitTypeInsn(opcode, owner);
                        if (opcode == Opcodes.NEW
                            && owner.endsWith("RedirectMixinTarget$Product")) {
                            awaitingDuplicate = true;
                        }
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        if (awaitingDuplicate && opcode == Opcodes.DUP) {
                            awaitingDuplicate = false;
                            return;
                        }
                        awaitingDuplicate = false;
                        super.visitInsn(opcode);
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }

    private static void verifyShape(byte[] bytes) {
        final int[] redirects = new int[1];
        final int[] arrays = new int[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access, String name, String descriptor,
                String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitInvokeDynamicInsn(
                        String name, String descriptor,
                        org.objectweb.asm.Handle bootstrap, Object... arguments) {
                        if ("mcrepl$hook".equals(name)) redirects[0]++;
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        if (opcode == Opcodes.ANEWARRAY) arrays[0]++;
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        check(redirects[0] == 11, "one exact typed call site is emitted per selection");
        check(arrays[0] == 0, "redirects allocate no argument arrays");
    }

    private static void verifyCompileValidator() throws Exception {
        String resource = '/' + Definition.class.getName().replace('.', '/') + ".class";
        Map<String, byte[]> definitions = new LinkedHashMap<String, byte[]>();
        definitions.put(Definition.class.getName(), readResource(resource));
        File classes = new File(LateMixinRedirectFixture.class.getProtectionDomain()
            .getCodeSource().getLocation().toURI());
        MixinCompileValidator.validate(definitions, Collections.singletonList(classes));
        new LateMixinManager(null).stage(Definition.class);
        try {
            new LateMixinManager(null).stage(ConflictingDefinition.class);
            throw new AssertionError("overlapping redirect definitions were accepted");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("conflicts"),
                "overlapping exact redirect selections fail before publication");
        }
    }

    private static byte[] resourceBytes() throws Exception {
        return readResource(RESOURCE);
    }

    private static byte[] readResource(String name) throws Exception {
        InputStream input = LateMixinRedirectFixture.class.getResourceAsStream(name);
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

    @Mixin(RedirectMixinTarget.class)
    public static final class Definition {
        private Definition() {}

        @Redirect(
            method = "invokeInstance",
            descriptor = "(I)I",
            at = @At(
                value = "INVOKE",
                owner = RedirectMixinTarget.class,
                name = "helper",
                ordinal = 1))
        public static int invoke(RedirectMixinTarget self, int input) {
            return input;
        }

        @Redirect(
            method = "getInstance",
            descriptor = "()I",
            at = @At(
                value = "FIELD_GET",
                owner = RedirectMixinTarget.class,
                name = "value",
                ordinal = 0))
        public static int fieldGet(RedirectMixinTarget self) {
            return 0;
        }

        @Redirect(
            method = "setStatic",
            descriptor = "(J)V",
            at = @At(
                value = "FIELD_SET",
                owner = RedirectMixinTarget.class,
                name = "staticValue",
                all = true))
        public static void staticFieldSet(long value) {}

        @Redirect(
            method = "invokeStaticOwner",
            descriptor = "(I)I",
            at = @At(
                value = "INVOKE",
                owner = RedirectMixinTarget.class,
                name = "staticOwnerHelper",
                ordinal = 0),
            staticTarget = true)
        public static int staticOwnerInvocation(
            RedirectMixinTarget target,
            int value) {
            return value;
        }

        @Redirect(
            method = "constructNested",
            descriptor =
                "(I)Ldev/mcrepl/universal/fixture/RedirectMixinTarget$Product;",
            at = @At(
                value = "NEW",
                owner = RedirectMixinTarget.Product.class,
                ordinal = 0))
        public static RedirectMixinTarget.Product construct(int value) {
            return new RedirectMixinTarget.Product(value);
        }
    }

    @Mixin(RedirectMixinTarget.class)
    public static final class ConflictingDefinition {
        private ConflictingDefinition() {}

        @Redirect(
            method = "getInstance",
            descriptor = "()I",
            at = @At(
                value = "FIELD_GET",
                owner = RedirectMixinTarget.class,
                name = "value",
                ordinal = 0))
        public static int first(RedirectMixinTarget self) {
            return 0;
        }

        @Redirect(
            method = "getInstance",
            descriptor = "()I",
            at = @At(
                value = "FIELD_GET",
                owner = RedirectMixinTarget.class,
                name = "value",
                all = true))
        public static int second(RedirectMixinTarget self) {
            return 0;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static int productValue(Object product) throws Exception {
        return product.getClass().getField("value").getInt(product);
    }

    private static final class Plan {
        final int id;
        final Method target;
        final Method handler;
        final String kind;
        final String owner;
        final String selectedName;
        final String selectedDescriptor;
        final boolean selectedStatic;
        final int ordinal;
        final boolean all;

        Plan(
            int id,
            Method target,
            Method handler,
            String kind,
            String owner,
            String selectedName,
            String selectedDescriptor,
            boolean selectedStatic,
            int ordinal,
            boolean all) {
            this.id = id;
            this.target = target;
            this.handler = handler;
            this.kind = kind;
            this.owner = owner;
            this.selectedName = selectedName;
            this.selectedDescriptor = selectedDescriptor;
            this.selectedStatic = selectedStatic;
            this.ordinal = ordinal;
            this.all = all;
        }
    }

    private static final class ByteLoader extends ClassLoader {
        private final byte[] bytes;

        ByteLoader(byte[] bytes) {
            super(LateMixinRedirectFixture.class.getClassLoader());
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
