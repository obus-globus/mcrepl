package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

/** Proves that uninstall severs linked sites and releases the payload class loader. */
public final class LateMixinCallSiteFixture {
    private static final String HANDLER = "dev.mcrepl.universal.DisposableLateMixinHandler";
    private static final String RESOURCE =
        "/dev/mcrepl/universal/DisposableLateMixinHandler.class";
    private static final String PROPERTY = "mcrepl.fixture.mutable-call-site";

    private LateMixinCallSiteFixture() {}

    public static void main(String[] arguments) throws Throwable {
        System.clearProperty(PROPERTY);
        verifyBootstrapFallbacks();
        verifyValueCallSites();
        WeakReference<ClassLoader> loader = exercise();
        for (int attempt = 0; attempt < 100 && loader.get() != null; attempt++) {
            System.gc();
            System.runFinalization();
            Thread.sleep(10L);
        }
        check(loader.get() == null, "severed call site releases disposable payload loader");
        System.clearProperty(PROPERTY);
        System.out.println("PASS: severable exact-typed Mixin call sites");
    }

    private static void verifyBootstrapFallbacks() throws Throwable {
        System.getProperties().remove(LateMixinDispatcher.PROPERTY_KEY);
        Class<?> bridge = Class.forName(BootstrapBridge.BRIDGE_OWNER.replace('/', '.'));
        Method bootstrap = bridge.getMethod(
            "bootstrap", MethodHandles.Lookup.class, String.class, MethodType.class,
            Integer.TYPE, Integer.TYPE);
        int skip = bridge.getField("FAILURE_SKIP").getInt(null);
        int keepResult = bridge.getField("FAILURE_KEEP_RESULT").getInt(null);
        int fail = bridge.getField("FAILURE_THROW").getInt(null);
        MethodType referenceType =
            MethodType.methodType(Object.class, Object.class, String.class);
        CallSite reference = (CallSite) bootstrap.invoke(
            null, MethodHandles.lookup(), "mcrepl$hook", referenceType, Integer.valueOf(7170),
            Integer.valueOf(keepResult));
        MethodHandle invoker = reference.dynamicInvoker();
        Object original = new Object();
        Object retained = (Object) invoker.invokeExact(original, "inactive");
        check(retained == original,
            "inactive return modifier preserves the original result");

        MethodType voidType = MethodType.methodType(Void.TYPE, String.class);
        CallSite noOp = (CallSite) bootstrap.invoke(
            null, MethodHandles.lookup(), "mcrepl$hook", voidType, Integer.valueOf(7170),
            Integer.valueOf(skip));
        noOp.dynamicInvoker().invokeExact("inactive");

        // A replacement shaped like a return modifier, e.g. static int max(int, int), must not
        // invent its first argument as the result.
        MethodType replacementType = MethodType.methodType(Integer.TYPE, Integer.TYPE, Integer.TYPE);
        CallSite replacement = (CallSite) bootstrap.invoke(
            null, MethodHandles.lookup(), "mcrepl$hook", replacementType, Integer.valueOf(7171),
            Integer.valueOf(fail));
        boolean threw = false;
        try {
            int ignored = (int) replacement.dynamicInvoker().invokeExact(1, 2);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "inactive replacement throws instead of guessing a result");
    }

    private static void verifyValueCallSites() throws Throwable {
        LateMixinDispatcher dispatcher = new LateMixinDispatcher();
        Method increment = LateMixinCallSiteFixture.class.getDeclaredMethod(
            "increment", Integer.TYPE, String.class);
        increment.setAccessible(true);
        dispatcher.register(
            8181, "fixture", increment, LateMixinDispatcher.FailureMode.IDENTITY);
        MethodHandle value = dispatcher.link(
            8181, MethodType.methodType(Integer.TYPE, Integer.TYPE, String.class))
            .dynamicInvoker();
        int changed = (int) value.invokeExact(41, "success");
        check(changed == 42, "value-producing handler preserves exact primitive type");
        dispatcher.unregister(8181);
        int severed = (int) value.invokeExact(41, "severed");
        check(severed == 41, "severed identity hook retains original primitive");

        Method failing = LateMixinCallSiteFixture.class.getDeclaredMethod(
            "failInt", Integer.TYPE, String.class);
        failing.setAccessible(true);
        dispatcher.register(
            8182, "fixture", failing, LateMixinDispatcher.FailureMode.IDENTITY);
        MethodHandle guarded = dispatcher.link(
            8182, MethodType.methodType(Integer.TYPE, Integer.TYPE, String.class))
            .dynamicInvoker();
        int retained = (int) guarded.invokeExact(73, "failure");
        check(retained == 73, "failed identity hook retains original primitive");

        Method failingReference = LateMixinCallSiteFixture.class.getDeclaredMethod(
            "failReference", Object.class, String.class);
        failingReference.setAccessible(true);
        dispatcher.register(
            8184, "fixture", failingReference, LateMixinDispatcher.FailureMode.IDENTITY);
        MethodHandle guardedReference = dispatcher.link(
            8184, MethodType.methodType(Object.class, Object.class, String.class))
            .dynamicInvoker();
        Object original = new Object();
        Object retainedReference =
            (Object) guardedReference.invokeExact(original, "reference failure");
        check(retainedReference == original,
            "failed identity hook retains original reference");

        dispatcher.register(
            8183, "fixture", failing, LateMixinDispatcher.FailureMode.PROPAGATE);
        MethodHandle propagating = dispatcher.link(
            8183, MethodType.methodType(Integer.TYPE, Integer.TYPE, String.class))
            .dynamicInvoker();
        try {
            int ignored = (int) propagating.invokeExact(1, "propagate");
            throw new AssertionError("propagating hook returned " + ignored);
        } catch (IllegalStateException expected) {
            check("propagate".equals(expected.getMessage()),
                "value handler failure propagates without fabrication");
        }
        dispatcher.close();
    }

    private static WeakReference<ClassLoader> exercise() throws Throwable {
        final byte[] bytes = resourceBytes();
        ClassLoader parent = LateMixinCallSiteFixture.class.getClassLoader();
        ClassLoader disposable = new ClassLoader(parent) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve)
                throws ClassNotFoundException {
                if (!HANDLER.equals(name)) return super.loadClass(name, resolve);
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) loaded = defineClass(name, bytes, 0, bytes.length);
                    if (resolve) resolveClass(loaded);
                    return loaded;
                }
            }
        };
        Class<?> handlerClass = Class.forName(HANDLER, true, disposable);
        Method handler = handlerClass.getDeclaredMethod("accept", String.class);
        LateMixinDispatcher dispatcher = new LateMixinDispatcher();
        int hookId = 7171;
        dispatcher.register(
            hookId, "fixture", handler, LateMixinDispatcher.FailureMode.SWALLOW);
        CallSite site = dispatcher.link(
            hookId, MethodType.methodType(Void.TYPE, String.class));
        MethodHandle invoker = site.dynamicInvoker();
        invoker.invokeExact("linked");
        check("linked".equals(System.getProperty(PROPERTY)), "linked handler dispatches");

        dispatcher.unregister(hookId);
        invoker.invokeExact("stale");
        check("linked".equals(System.getProperty(PROPERTY)),
            "unregistered call site is synchronously retargeted to no-op");
        dispatcher.close();
        return new WeakReference<ClassLoader>(disposable);
    }

    private static byte[] resourceBytes() throws Exception {
        InputStream input = LateMixinCallSiteFixture.class.getResourceAsStream(RESOURCE);
        if (input == null) throw new IllegalStateException("missing fixture resource " + RESOURCE);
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

    private static int increment(int original, String label) {
        return original + 1;
    }

    private static int failInt(int original, String label) {
        throw new IllegalStateException(label);
    }

    private static Object failReference(Object original, String label) {
        throw new IllegalStateException(label);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
