package dev.mcrepl.universal.hook;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bootstrap-visible class referenced by transformed game bytecode. It links only to JDK classes.
 *
 * <p>The bootstrap loader can never redefine a class, and a JVM may still hold an older mcREPL's
 * bridge after a newer one replaced that core. Any change to this class's members or behavior
 * must therefore bump the {@code V2} suffix, and every reference to it, so a newer payload never
 * links against a stale copy.
 */
public final class HookBridgeV2 {
    /** Inject handlers: an inactive site does nothing. */
    public static final int FAILURE_SKIP = 0;
    /** Return modifiers: an inactive site returns the original result, its first argument. */
    public static final int FAILURE_KEEP_RESULT = 1;
    /** Replacements and redirects: an inactive site throws, because no result can be invented. */
    public static final int FAILURE_THROW = 2;

    private static final String DISPATCHER_KEY = "dev.mcrepl.universal.main-thread-dispatcher.v1";
    private static final String MIXIN_DISPATCHER_KEY = "dev.mcrepl.universal.mixin-dispatcher.v1";
    private static final MethodHandle NO_OP;
    private static final Set<String> reportedFailures =
        Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static volatile Binding serverDrain;
    private static volatile Binding clientDrain;
    private static volatile Binding mixinLink;

    static {
        try {
            NO_OP = MethodHandles.lookup().findStatic(
                HookBridgeV2.class, "noOp", MethodType.methodType(Void.TYPE));
        } catch (NoSuchMethodException failure) {
            throw new ExceptionInInitializerError(failure);
        } catch (IllegalAccessException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private HookBridgeV2() {}

    public static void drainServer() {
        Binding binding = bind(serverDrain, DISPATCHER_KEY, "drainServer");
        serverDrain = binding;
        invoke(binding, "drainServer");
    }

    public static void drainClient() {
        Binding binding = bind(clientDrain, DISPATCHER_KEY, "drainClient");
        clientDrain = binding;
        invoke(binding, "drainClient");
    }

    /** Links a transformed game call site once, after which the JVM invokes its typed target directly. */
    public static CallSite bootstrap(
        MethodHandles.Lookup lookup,
        String name,
        MethodType type,
        int hookId,
        int failureMode) {
        String failureKey = "Mixin hook " + hookId + " link";
        try {
            Binding binding = bind(mixinLink, MIXIN_DISPATCHER_KEY, "link", Integer.TYPE, MethodType.class);
            mixinLink = binding;
            if (binding == null) return inactive(hookId, type, failureMode);
            Object linked = binding.method.invoke(binding.dispatcher, Integer.valueOf(hookId), type);
            if (!(linked instanceof CallSite)) {
                throw new IllegalStateException("Mixin dispatcher returned no CallSite for hook " + hookId);
            }
            return (CallSite) linked;
        } catch (InvocationTargetException failure) {
            report(failureKey, failure.getCause() == null ? failure : failure.getCause());
            return inactive(hookId, type, failureMode);
        } catch (Throwable failure) {
            report(failureKey, failure);
            return inactive(hookId, type, failureMode);
        }
    }

    private static ConstantCallSite inactive(int hookId, MethodType type, int failureMode) {
        MethodHandle target;
        Class<?> result = type.returnType();
        if (failureMode == FAILURE_SKIP && result == Void.TYPE) {
            target = MethodHandles.dropArguments(NO_OP, 0, type.parameterList());
        } else if (failureMode == FAILURE_KEEP_RESULT
            && type.parameterCount() > 0 && type.parameterType(0) == result) {
            target = MethodHandles.identity(result);
            if (type.parameterCount() > 1) {
                target = MethodHandles.dropArguments(
                    target, 1, type.parameterList().subList(1, type.parameterCount()));
            }
        } else {
            MethodHandle throwing = MethodHandles.throwException(result, IllegalStateException.class);
            throwing = MethodHandles.insertArguments(
                throwing, 0, new IllegalStateException("mcREPL hook " + hookId + " is inactive"));
            target = MethodHandles.dropArguments(throwing, 0, type.parameterList());
        }
        return new ConstantCallSite(target);
    }

    private static void noOp() {}

    /**
     * Resolves the dispatcher currently published under {@code key}. A dispatcher that is gone or
     * replaced is never kept, so a stopped core's loader does not stay reachable from here.
     */
    private static Binding bind(Binding cached, String key, String methodName, Class<?>... parameters) {
        Object dispatcher = System.getProperties().get(key);
        if (dispatcher == null) return null;
        if (cached != null && cached.dispatcher == dispatcher) return cached;
        try {
            return new Binding(dispatcher, dispatcher.getClass().getMethod(methodName, parameters));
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

    /** Reports the first failure of each operation; the game keeps running and later calls retry. */
    private static void report(String operation, Throwable failure) {
        if (!reportedFailures.add(operation)) return;
        System.err.println("[mcrepl] hook bridge " + operation + " failed (repeats are not reported): " + failure);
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
