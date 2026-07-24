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
            if (dispatcher == null) return inactive(type);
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
            return inactive(type);
        } catch (Throwable failure) {
            reportOnce(failure);
            return inactive(type);
        }
    }

    private static ConstantCallSite inactive(MethodType type) {
        MethodHandle target;
        Class<?> result = type.returnType();
        if (result == Void.TYPE) {
            target = MethodHandles.dropArguments(NO_OP, 0, type.parameterList());
        } else if (type.parameterCount() > 0 && type.parameterType(0) == result) {
            // A return modifier receives the original result first, so a missing or failed
            // dispatcher can safely preserve the unmodified game result.
            target = MethodHandles.identity(result);
            if (type.parameterCount() > 1) {
                target = MethodHandles.dropArguments(
                    target, 1, type.parameterList().subList(1, type.parameterCount()));
            }
        } else {
            MethodHandle throwing = MethodHandles.throwException(
                result, IllegalStateException.class);
            throwing = MethodHandles.insertArguments(
                throwing, 0, new IllegalStateException("mcREPL hook is inactive"));
            target = MethodHandles.dropArguments(throwing, 0, type.parameterList());
        }
        return new ConstantCallSite(target);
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
