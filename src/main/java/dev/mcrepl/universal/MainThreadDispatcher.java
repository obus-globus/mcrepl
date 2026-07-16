package dev.mcrepl.universal;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Process-wide server-main queue. The public drain method is also a cross-classloader reflection ABI. */
public final class MainThreadDispatcher {
    public static final String RENDEZVOUS_KEY = "dev.mcrepl.universal.main-thread-dispatcher.v1";

    private static final int MAX_QUEUED = 256;
    private static final int MAX_PER_TICK = 64;

    private final ConcurrentLinkedQueue<FutureTask<?>> serverQueue =
        new ConcurrentLinkedQueue<FutureTask<?>>();
    private final ConcurrentLinkedQueue<FutureTask<?>> clientQueue =
        new ConcurrentLinkedQueue<FutureTask<?>>();
    private final AtomicInteger serverQueued = new AtomicInteger();
    private final AtomicInteger clientQueued = new AtomicInteger();
    private volatile boolean closed;
    private volatile String lastServerThreadName;
    private volatile long lastServerThreadId = -1L;
    private volatile String lastClientThreadName;
    private volatile long lastClientThreadId = -1L;

    void installRendezvous() {
        Properties properties = System.getProperties();
        synchronized (properties) {
            Object existing = properties.get(RENDEZVOUS_KEY);
            if (existing != null && existing != this) {
                throw new IllegalStateException("another main-thread dispatcher already owns the process rendezvous");
            }
            closed = false;
            properties.put(RENDEZVOUS_KEY, this);
        }
    }

    <T> T submitServer(Callable<T> callable, long timeoutMillis) throws Exception {
        return submit(serverQueue, serverQueued, callable, timeoutMillis, "server main");
    }

    <T> T submitClient(Callable<T> callable, long timeoutMillis) throws Exception {
        return submit(clientQueue, clientQueued, callable, timeoutMillis, "client main");
    }

    private <T> T submit(
        ConcurrentLinkedQueue<FutureTask<?>> queue,
        AtomicInteger queued,
        Callable<T> callable,
        long timeoutMillis,
        String lane) throws Exception {
        if (closed) throw new IllegalStateException("main-thread dispatcher is stopped");
        int depth = queued.incrementAndGet();
        if (depth > MAX_QUEUED) {
            queued.decrementAndGet();
            throw new IllegalStateException(lane + " queue is full (maximum " + MAX_QUEUED + ")");
        }

        FutureTask<T> task = new FutureTask<T>(callable);
        queue.add(task);
        if (closed && queue.remove(task)) {
            queued.decrementAndGet();
            task.cancel(false);
            throw new IllegalStateException("main-thread dispatcher stopped while accepting work");
        }
        try {
            return task.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException("server-main task failed", cause);
        } catch (TimeoutException timeout) {
            if (queue.remove(task)) queued.decrementAndGet();
            task.cancel(false);
            throw new TimeoutException("timed out after " + timeoutMillis + "ms waiting for the " + lane + " thread");
        }
    }

    /** Called by injected bytecode. Never let a dispatcher failure escape into Minecraft's tick loop. */
    @SuppressWarnings("deprecation")
    public void drainServer() {
        Thread thread = Thread.currentThread();
        lastServerThreadName = thread.getName();
        lastServerThreadId = thread.getId();
        drain(serverQueue, serverQueued);
    }

    /** Called by injected bytecode. Never let a dispatcher failure escape into Minecraft's tick loop. */
    @SuppressWarnings("deprecation")
    public void drainClient() {
        Thread thread = Thread.currentThread();
        lastClientThreadName = thread.getName();
        lastClientThreadId = thread.getId();
        drain(clientQueue, clientQueued);
    }

    private static void drain(ConcurrentLinkedQueue<FutureTask<?>> queue, AtomicInteger queued) {
        for (int i = 0; i < MAX_PER_TICK; i++) {
            FutureTask<?> task = queue.poll();
            if (task == null) return;
            queued.decrementAndGet();
            task.run();
        }
    }

    boolean hasObservedServerDrain() {
        return lastServerThreadName != null;
    }

    boolean hasObservedClientDrain() {
        return lastClientThreadName != null;
    }

    void close() {
        closed = true;
        Properties properties = System.getProperties();
        synchronized (properties) {
            if (properties.get(RENDEZVOUS_KEY) == this) properties.remove(RENDEZVOUS_KEY);
        }
        cancel(serverQueue, serverQueued);
        cancel(clientQueue, clientQueued);
    }

    private static void cancel(ConcurrentLinkedQueue<FutureTask<?>> queue, AtomicInteger queued) {
        FutureTask<?> task;
        while ((task = queue.poll()) != null) {
            queued.decrementAndGet();
            task.cancel(false);
        }
    }

    Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("serverQueueDepth", Integer.valueOf(serverQueued.get()));
        result.put("clientQueueDepth", Integer.valueOf(clientQueued.get()));
        result.put("closed", Boolean.valueOf(closed));
        if (lastServerThreadName != null) {
            result.put("lastServerThreadName", lastServerThreadName);
            result.put("lastServerThreadId", Long.valueOf(lastServerThreadId));
        }
        if (lastClientThreadName != null) {
            result.put("lastClientThreadName", lastClientThreadName);
            result.put("lastClientThreadId", Long.valueOf(lastClientThreadId));
        }
        return result;
    }
}
