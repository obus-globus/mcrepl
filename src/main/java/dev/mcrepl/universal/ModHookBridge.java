package dev.mcrepl.universal;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Game-loader bridge used by the ordinary Fabric/Forge startup Mixin. */
public final class ModHookBridge {
    private static volatile Object cachedServerDispatcher;
    private static volatile Method cachedServerDrain;
    private static volatile Object cachedClientDispatcher;
    private static volatile Method cachedClientDrain;
    private static volatile boolean reportedFailure;

    private ModHookBridge() {}

    public static void drainServer() {
        invoke("drainServer", true);
    }

    public static void drainClient() {
        invoke("drainClient", false);
    }

    private static void invoke(String methodName, boolean server) {
        try {
            Object dispatcher = System.getProperties().get(MainThreadDispatcher.RENDEZVOUS_KEY);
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
        System.err.println("[mcrepl] mod hook bridge disabled by failure: " + failure);
    }
}
