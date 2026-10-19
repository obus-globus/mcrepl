package dev.mcrepl.universal;

import java.lang.reflect.Method;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Process-wide callback registry linked once through the bootstrap-visible hook bridge. */
public final class LateMixinDispatcher {
    static final String PROPERTY_KEY = "dev.mcrepl.universal.mixin-dispatcher.v1";

    private static final MethodHandle REPORT_FAILURE;
    private static final MethodHandle NO_OP;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            REPORT_FAILURE = lookup.findVirtual(
                LateMixinDispatcher.class,
                "reportFailure",
                MethodType.methodType(Void.TYPE, Integer.TYPE, Throwable.class));
            NO_OP = lookup.findStatic(
                LateMixinDispatcher.class, "noOp", MethodType.methodType(Void.TYPE));
        } catch (NoSuchMethodException failure) {
            throw new ExceptionInInitializerError(failure);
        } catch (IllegalAccessException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private final ConcurrentMap<Integer, Handler> handlers = new ConcurrentHashMap<Integer, Handler>();
    // Never pruned on unregister: a call site in a still-running old method version may link after
    // removal and must still receive its operation's typed fallback rather than a throwing one.
    private final ConcurrentMap<Integer, FailureMode> modes =
        new ConcurrentHashMap<Integer, FailureMode>();
    private final Set<Integer> reportedFailures = ConcurrentHashMap.newKeySet();

    void installRendezvous() {
        System.getProperties().put(PROPERTY_KEY, this);
    }

    /** Registers a handler; {@code description} names its installation in failure reports. */
    void register(int id, String description, Method method, FailureMode mode) {
        final MethodHandle target;
        try {
            target = MethodHandles.lookup().unreflect(method);
        } catch (IllegalAccessException inaccessible) {
            throw new IllegalArgumentException("cannot link Mixin handler " + method, inaccessible);
        }
        if (modes.putIfAbsent(Integer.valueOf(id), mode) != null) {
            throw new IllegalStateException("duplicate hook id " + id);
        }
        handlers.put(Integer.valueOf(id), new Handler(id, description, target, mode));
    }

    void unregister(int id) {
        Handler handler = handlers.remove(Integer.valueOf(id));
        if (handler != null) handler.sever();
        reportedFailures.remove(Integer.valueOf(id));
    }

    void close() {
        for (Handler handler : handlers.values()) handler.sever();
        handlers.clear();
        modes.clear();
        reportedFailures.clear();
        System.getProperties().remove(PROPERTY_KEY, this);
    }

    /** Invoked reflectively once by the bootstrap bridge for each typed game call site. */
    public CallSite link(int id, MethodType type) {
        Handler handler = handlers.get(Integer.valueOf(id));
        FailureMode mode = modes.get(Integer.valueOf(id));
        if (handler == null) return fallbackSite(
            id, mode == null ? FailureMode.PROPAGATE : mode, type);
        MethodHandle target = handler.target();
        if (target == null) return fallbackSite(id, handler.mode, type);
        if (!target.type().equals(type)) {
            throw new IllegalStateException("hook " + id + " has handler type "
                + target.type() + ", requested " + type);
        }

        MethodHandle linked = target;
        if (handler.mode == FailureMode.SWALLOW) {
            if (type.returnType() != Void.TYPE) {
                throw new IllegalStateException("swallow hook " + id + " must return void");
            }
            MethodHandle reporter = MethodHandles.insertArguments(
                REPORT_FAILURE.bindTo(this), 0, Integer.valueOf(id));
            reporter = MethodHandles.dropArguments(reporter, 1, type.parameterList());
            linked = MethodHandles.catchException(target, Throwable.class, reporter);
        } else if (handler.mode == FailureMode.IDENTITY) {
            MethodHandle fallback = reportingIdentity(id, type);
            linked = MethodHandles.catchException(target, Throwable.class, fallback);
        }
        return handler.link(linked, fallback(id, handler.mode, type));
    }

    private static MethodHandle noOp(MethodType type) {
        if (type.returnType() != Void.TYPE) {
            throw new IllegalArgumentException("no-op call site must return void: " + type);
        }
        return MethodHandles.dropArguments(NO_OP, 0, type.parameterList());
    }

    private static CallSite fallbackSite(int id, FailureMode mode, MethodType type) {
        MutableCallSite site = new MutableCallSite(type);
        site.setTarget(fallback(id, mode, type));
        return site;
    }

    private static MethodHandle fallback(int id, FailureMode mode, MethodType type) {
        if (mode == FailureMode.SWALLOW) return noOp(type);
        if (mode == FailureMode.IDENTITY) {
            Class<?> result = type.returnType();
            if (result == Void.TYPE || type.parameterCount() == 0
                || type.parameterType(0) != result) {
                throw new IllegalArgumentException(
                    "identity hook type must begin with its non-void return type: " + type);
            }
            MethodHandle identity = MethodHandles.identity(result);
            if (type.parameterCount() > 1) {
                identity = MethodHandles.dropArguments(
                    identity, 1, type.parameterList().subList(1, type.parameterCount()));
            }
            return identity;
        }
        MethodHandle throwing = MethodHandles.throwException(
            type.returnType(), IllegalStateException.class);
        throwing = MethodHandles.insertArguments(
            throwing, 0, new IllegalStateException("mcREPL hook " + id + " is not active"));
        return MethodHandles.dropArguments(throwing, 0, type.parameterList());
    }

    private MethodHandle reportingIdentity(int id, MethodType type) {
        Class<?> result = type.returnType();
        if (result == Void.TYPE || type.parameterCount() == 0
            || type.parameterType(0) != result) {
            throw new IllegalArgumentException(
                "identity hook type must begin with its non-void return type: " + type);
        }
        String suffix;
        Class<?> methodType;
        if (!result.isPrimitive()) {
            suffix = "Reference";
            methodType = Object.class;
        } else if (result == Boolean.TYPE) {
            suffix = "Boolean";
            methodType = Boolean.TYPE;
        } else if (result == Byte.TYPE) {
            suffix = "Byte";
            methodType = Byte.TYPE;
        } else if (result == Short.TYPE) {
            suffix = "Short";
            methodType = Short.TYPE;
        } else if (result == Character.TYPE) {
            suffix = "Char";
            methodType = Character.TYPE;
        } else if (result == Integer.TYPE) {
            suffix = "Int";
            methodType = Integer.TYPE;
        } else if (result == Long.TYPE) {
            suffix = "Long";
            methodType = Long.TYPE;
        } else if (result == Float.TYPE) {
            suffix = "Float";
            methodType = Float.TYPE;
        } else if (result == Double.TYPE) {
            suffix = "Double";
            methodType = Double.TYPE;
        } else {
            throw new IllegalArgumentException("unsupported identity return type " + result);
        }
        try {
            MethodHandle identity = MethodHandles.lookup().findVirtual(
                LateMixinDispatcher.class,
                "reportAndReturn" + suffix,
                MethodType.methodType(methodType,
                    Integer.TYPE, Throwable.class, methodType)).bindTo(this);
            identity = MethodHandles.insertArguments(identity, 0, Integer.valueOf(id));
            if (!result.isPrimitive()) {
                identity = identity.asType(MethodType.methodType(
                    result, Throwable.class, result));
            }
            if (type.parameterCount() > 1) {
                identity = MethodHandles.dropArguments(
                    identity, 2, type.parameterList().subList(1, type.parameterCount()));
            }
            return identity;
        } catch (NoSuchMethodException failure) {
            throw new IllegalStateException(failure);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void noOp() {}

    private void reportFailure(int id, Throwable failure) {
        reportOnce(id, failure);
    }

    private Object reportAndReturnReference(int id, Throwable failure, Object original) {
        reportOnce(id, failure);
        return original;
    }

    private boolean reportAndReturnBoolean(int id, Throwable failure, boolean original) {
        reportOnce(id, failure);
        return original;
    }

    private byte reportAndReturnByte(int id, Throwable failure, byte original) {
        reportOnce(id, failure);
        return original;
    }

    private short reportAndReturnShort(int id, Throwable failure, short original) {
        reportOnce(id, failure);
        return original;
    }

    private char reportAndReturnChar(int id, Throwable failure, char original) {
        reportOnce(id, failure);
        return original;
    }

    private int reportAndReturnInt(int id, Throwable failure, int original) {
        reportOnce(id, failure);
        return original;
    }

    private long reportAndReturnLong(int id, Throwable failure, long original) {
        reportOnce(id, failure);
        return original;
    }

    private float reportAndReturnFloat(int id, Throwable failure, float original) {
        reportOnce(id, failure);
        return original;
    }

    private double reportAndReturnDouble(int id, Throwable failure, double original) {
        reportOnce(id, failure);
        return original;
    }

    private void reportOnce(int id, Throwable failure) {
        if (!reportedFailures.add(Integer.valueOf(id))) return;
        Handler handler = handlers.get(Integer.valueOf(id));
        System.err.println("[mcrepl] Mixin-style hook " + id
            + (handler == null ? "" : " (" + handler.description + ")")
            + " handler failed: " + failure);
        failure.printStackTrace(System.err);
    }

    private static final class Handler {
        final int id;
        final String description;
        MethodHandle target;
        final FailureMode mode;
        private final List<MutableCallSite> sites = new ArrayList<MutableCallSite>();
        private boolean active = true;

        Handler(int id, String description, MethodHandle target, FailureMode mode) {
            this.id = id;
            this.description = description;
            this.target = target;
            this.mode = mode;
        }

        synchronized MethodHandle target() {
            return active ? target : null;
        }

        synchronized CallSite link(MethodHandle linked, MethodHandle fallback) {
            MutableCallSite site = new MutableCallSite(linked.type());
            if (active) {
                site.setTarget(linked);
                sites.add(site);
            } else {
                site.setTarget(fallback);
            }
            return site;
        }

        synchronized void sever() {
            if (!active) return;
            active = false;
            MutableCallSite[] changed = sites.toArray(new MutableCallSite[sites.size()]);
            for (MutableCallSite site : changed) site.setTarget(fallback(id, mode, site.type()));
            if (changed.length != 0) MutableCallSite.syncAll(changed);
            sites.clear();
            target = null;
        }
    }

    enum FailureMode {
        SWALLOW,
        IDENTITY,
        PROPAGATE
    }
}
