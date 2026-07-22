package dev.mcrepl.universal;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Process-wide callback registry reached reflectively through the bootstrap-visible hook bridge. */
public final class LateMixinDispatcher {
    static final String PROPERTY_KEY = "dev.mcrepl.universal.mixin-dispatcher.v1";

    private final ConcurrentMap<Integer, Method> handlers = new ConcurrentHashMap<Integer, Method>();
    private final Set<Integer> reportedFailures = ConcurrentHashMap.newKeySet();

    void installRendezvous() {
        System.getProperties().put(PROPERTY_KEY, this);
    }

    void register(int id, Method method) {
        Method previous = handlers.putIfAbsent(Integer.valueOf(id), method);
        if (previous != null) throw new IllegalStateException("duplicate hook id " + id);
    }

    void unregister(int id) {
        handlers.remove(Integer.valueOf(id));
        reportedFailures.remove(Integer.valueOf(id));
    }

    void close() {
        handlers.clear();
        reportedFailures.clear();
        System.getProperties().remove(PROPERTY_KEY, this);
    }

    /** Invoked by the bootstrap bridge; public because the bridge deliberately shares no core types. */
    public void invoke(int id, Object[] arguments) {
        Method handler = handlers.get(Integer.valueOf(id));
        if (handler == null) return;
        try {
            handler.invoke(null, arguments);
        } catch (InvocationTargetException failure) {
            reportOnce(id, failure.getCause() == null ? failure : failure.getCause());
        } catch (Throwable failure) {
            reportOnce(id, failure);
        }
    }

    private void reportOnce(int id, Throwable failure) {
        if (!reportedFailures.add(Integer.valueOf(id))) return;
        System.err.println("[mcrepl] Mixin-style hook " + id + " handler failed: " + failure);
        failure.printStackTrace(System.err);
    }
}
