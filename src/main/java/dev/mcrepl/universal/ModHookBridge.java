package dev.mcrepl.universal;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Game-loader bridge used by the loader tick adapters and startup Mixins. The process dispatcher
 * may belong to another class loader's core, so it is reached only reflectively.
 */
public final class ModHookBridge {
    private static final Set<String> reportedFailures =
        Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static volatile Binding serverDrain;
    private static volatile Binding clientDrain;

    private ModHookBridge() {}

    public static void drainServer() {
        Binding binding = bind(serverDrain, "drainServer");
        serverDrain = binding;
        invoke(binding, "drainServer");
    }

    public static void drainClient() {
        Binding binding = bind(clientDrain, "drainClient");
        clientDrain = binding;
        invoke(binding, "drainClient");
    }

    /** A stopped or replaced dispatcher is never kept, so its core's loader stays collectable. */
    private static Binding bind(Binding cached, String methodName) {
        Object dispatcher = System.getProperties().get(MainThreadDispatcher.RENDEZVOUS_KEY);
        if (dispatcher == null) return null;
        if (cached != null && cached.dispatcher == dispatcher) return cached;
        try {
            return new Binding(dispatcher, dispatcher.getClass().getMethod(methodName));
        } catch (NoSuchMethodException failure) {
            report(methodName + " binding", failure);
            return null;
        }
    }

    private static void invoke(Binding binding, String operation) {
        if (binding == null) return;
        try {
            binding.method.invoke(binding.dispatcher);
        } catch (InvocationTargetException failure) {
            report(operation, failure.getCause() == null ? failure : failure.getCause());
        } catch (Throwable failure) {
            report(operation, failure);
        }
    }

    /** Reports the first failure of each operation; later ticks keep retrying. */
    private static void report(String operation, Throwable failure) {
        if (!reportedFailures.add(operation)) return;
        System.err.println("[mcrepl] mod hook bridge " + operation + " failed (repeats are not reported): " + failure);
    }

    private static final class Binding {
        final Object dispatcher;
        final Method method;

        Binding(Object dispatcher, Method method) {
            this.dispatcher = dispatcher;
            this.method = method;
        }
    }
}
