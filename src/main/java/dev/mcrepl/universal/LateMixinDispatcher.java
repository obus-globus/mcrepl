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
    private final Set<Integer> reportedFailures = ConcurrentHashMap.newKeySet();

    void installRendezvous() {
        System.getProperties().put(PROPERTY_KEY, this);
    }

    void register(int id, Method method) {
        final MethodHandle target;
        try {
            target = MethodHandles.lookup().unreflect(method);
        } catch (IllegalAccessException inaccessible) {
            throw new IllegalArgumentException("cannot link Mixin handler " + method, inaccessible);
        }
        Handler previous = handlers.putIfAbsent(
            Integer.valueOf(id), new Handler(target));
        if (previous != null) throw new IllegalStateException("duplicate hook id " + id);
    }

    void unregister(int id) {
        Handler handler = handlers.remove(Integer.valueOf(id));
        if (handler != null) handler.sever();
        reportedFailures.remove(Integer.valueOf(id));
    }

    void close() {
        for (Handler handler : handlers.values()) handler.sever();
        handlers.clear();
        reportedFailures.clear();
        System.getProperties().remove(PROPERTY_KEY, this);
    }

    /** Invoked reflectively once by the bootstrap bridge for each typed game call site. */
    public CallSite link(int id, MethodType type) {
        Handler handler = handlers.get(Integer.valueOf(id));
        if (handler == null) return noOpSite(type);
        MethodHandle target = handler.target();
        if (target == null) return noOpSite(type);
        if (!target.type().equals(type)) {
            throw new IllegalStateException("hook " + id + " has handler type "
                + target.type() + ", requested " + type);
        }

        MethodHandle reporter = MethodHandles.insertArguments(
            REPORT_FAILURE.bindTo(this), 0, Integer.valueOf(id));
        reporter = MethodHandles.dropArguments(reporter, 1, type.parameterList());
        MethodHandle guarded = MethodHandles.catchException(target, Throwable.class, reporter);
        return handler.link(guarded, noOp(type));
    }

    private static MethodHandle noOp(MethodType type) {
        return MethodHandles.dropArguments(NO_OP, 0, type.parameterList());
    }

    private static CallSite noOpSite(MethodType type) {
        MutableCallSite site = new MutableCallSite(type);
        site.setTarget(noOp(type));
        return site;
    }

    private static void noOp() {}

    private void reportFailure(int id, Throwable failure) {
        reportOnce(id, failure);
    }

    private void reportOnce(int id, Throwable failure) {
        if (!reportedFailures.add(Integer.valueOf(id))) return;
        System.err.println("[mcrepl] Mixin-style hook " + id + " handler failed: " + failure);
        failure.printStackTrace(System.err);
    }

    private static final class Handler {
        MethodHandle target;
        private final List<MutableCallSite> sites = new ArrayList<MutableCallSite>();
        private boolean active = true;

        Handler(MethodHandle target) {
            this.target = target;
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
            for (MutableCallSite site : changed) site.setTarget(noOp(site.type()));
            if (changed.length != 0) MutableCallSite.syncAll(changed);
            sites.clear();
            target = null;
        }
    }
}
