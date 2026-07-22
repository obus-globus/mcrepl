package dev.mcrepl.universal.hook;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Bootstrap-visible class referenced by transformed game bytecode. It links only to JDK classes. */
public final class HookBridge {
    private static final String DISPATCHER_KEY = "dev.mcrepl.universal.main-thread-dispatcher.v1";
    private static final String MIXIN_DISPATCHER_KEY = "dev.mcrepl.universal.mixin-dispatcher.v1";
    private static volatile Object cachedServerDispatcher;
    private static volatile Method cachedServerDrain;
    private static volatile Object cachedClientDispatcher;
    private static volatile Method cachedClientDrain;
    private static volatile Object cachedMixinDispatcher;
    private static volatile Method cachedMixinLink;
    private static volatile boolean reportedFailure;

    private static final MethodHandle NO_OP;

    static {
        try {
            NO_OP = MethodHandles.lookup().findStatic(
                HookBridge.class, "noOp", MethodType.methodType(Void.TYPE));
        } catch (NoSuchMethodException failure) {
            throw new ExceptionInInitializerError(failure);
        } catch (IllegalAccessException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private HookBridge() {}

    public static void drainServer() {
        invoke("drainServer", true);
    }

    public static void drainClient() {
        invoke("drainClient", false);
    }

    /** Links a transformed game call site once, after which the JVM invokes its typed target directly. */
    public static CallSite bootstrap(
        MethodHandles.Lookup lookup,
        String name,
        MethodType type,
        int hookId) {
        try {
            Object dispatcher = System.getProperties().get(MIXIN_DISPATCHER_KEY);
            if (dispatcher == null) return noOp(type);
            Method method = cachedMixinLink;
            if (dispatcher != cachedMixinDispatcher || method == null) {
                method = dispatcher.getClass().getMethod("link", Integer.TYPE, MethodType.class);
                cachedMixinDispatcher = dispatcher;
                cachedMixinLink = method;
            }
            Object linked = method.invoke(dispatcher, Integer.valueOf(hookId), type);
            if (!(linked instanceof CallSite)) {
                throw new IllegalStateException("Mixin dispatcher returned no CallSite for hook " + hookId);
            }
            return (CallSite) linked;
        } catch (InvocationTargetException failure) {
            reportOnce(failure.getCause() == null ? failure : failure.getCause());
            return noOp(type);
        } catch (Throwable failure) {
            reportOnce(failure);
            return noOp(type);
        }
    }

    private static ConstantCallSite noOp(MethodType type) {
        return new ConstantCallSite(MethodHandles.dropArguments(NO_OP, 0, type.parameterList()));
    }

    private static void noOp() {}

    private static void invoke(String methodName, boolean server) {
        try {
            Object dispatcher = System.getProperties().get(DISPATCHER_KEY);
            if (dispatcher == null) return;
            Object cachedDispatcher = server ? cachedServerDispatcher : cachedClientDispatcher;
            Method drain = server ? cachedServerDrain : cachedClientDrain;
            if (dispatcher != cachedDispatcher || drain == null) {
                drain = dispatcher.getClass().getMethod(methodName);
                if (server) {
                    cachedServerDispatcher = dispatcher;
                    cachedServerDrain = drain;
                } else {
                    cachedClientDispatcher = dispatcher;
                    cachedClientDrain = drain;
                }
            }
            drain.invoke(dispatcher);
        } catch (InvocationTargetException failure) {
            reportOnce(failure.getCause() == null ? failure : failure.getCause());
        } catch (Throwable failure) {
            reportOnce(failure);
        }
    }

    private static void reportOnce(Throwable failure) {
        if (reportedFailure) return;
        reportedFailure = true;
        System.err.println("[mcrepl] hook bridge disabled by failure: " + failure);
    }
}
