package dev.mcrepl.universal.hook;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Bootstrap-visible class referenced by transformed game bytecode. It links only to JDK classes. */
public final class HookBridge {
    private static final String DISPATCHER_KEY = "dev.mcrepl.universal.main-thread-dispatcher.v1";
    private static final String MIXIN_DISPATCHER_KEY = "dev.mcrepl.universal.mixin-dispatcher.v1";
    private static volatile Object cachedServerDispatcher;
    private static volatile Method cachedServerDrain;
    private static volatile Object cachedClientDispatcher;
    private static volatile Method cachedClientDrain;
    private static volatile Object cachedMixinDispatcher;
    private static volatile Method cachedMixinInvoke;
    private static volatile boolean reportedFailure;

    private HookBridge() {}

    public static void drainServer() {
        invoke("drainServer", true);
    }

    public static void drainClient() {
        invoke("drainClient", false);
    }

    public static void invoke(int hookId, Object[] arguments) {
        try {
            Object dispatcher = System.getProperties().get(MIXIN_DISPATCHER_KEY);
            if (dispatcher == null) return;
            Method method = cachedMixinInvoke;
            if (dispatcher != cachedMixinDispatcher || method == null) {
                method = dispatcher.getClass().getMethod("invoke", Integer.TYPE, Object[].class);
                cachedMixinDispatcher = dispatcher;
                cachedMixinInvoke = method;
            }
            method.invoke(dispatcher, Integer.valueOf(hookId), arguments);
        } catch (InvocationTargetException failure) {
            reportOnce(failure.getCause() == null ? failure : failure.getCause());
        } catch (Throwable failure) {
            reportOnce(failure);
        }
    }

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
