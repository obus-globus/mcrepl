package dev.mcrepl.universal;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Process-wide server-main queue. The public drain method is also a cross-classloader reflection ABI. */
public final class MainThreadDispatcher {
    public static final String RENDEZVOUS_KEY = "dev.mcrepl.universal.main-thread-dispatcher.v1";

    private static final int MAX_QUEUED = 256;
    private static final int MAX_PER_TICK = 64;

    private final ConcurrentLinkedQueue<DispatchTask<?>> serverQueue =
        new ConcurrentLinkedQueue<DispatchTask<?>>();
    private final ConcurrentLinkedQueue<DispatchTask<?>> clientQueue =
        new ConcurrentLinkedQueue<DispatchTask<?>>();
    private final AtomicInteger serverQueued = new AtomicInteger();
    private final AtomicInteger clientQueued = new AtomicInteger();
    private final AtomicInteger serverRunning = new AtomicInteger();
    private final AtomicInteger clientRunning = new AtomicInteger();
    private final AtomicLong nextTaskId = new AtomicLong();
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
        return submit(serverQueue, serverQueued, serverRunning, callable, timeoutMillis, "server main");
    }

    <T> T submitClient(Callable<T> callable, long timeoutMillis) throws Exception {
        return submit(clientQueue, clientQueued, clientRunning, callable, timeoutMillis, "client main");
    }

    private <T> T submit(
        ConcurrentLinkedQueue<DispatchTask<?>> queue,
        AtomicInteger queued,
        AtomicInteger running,
        Callable<T> callable,
        long timeoutMillis,
        String lane) throws Exception {
        if (closed) throw new IllegalStateException("main-thread dispatcher is stopped");
        int depth = queued.incrementAndGet();
        if (depth > MAX_QUEUED) {
            queued.decrementAndGet();
            throw new IllegalStateException(lane + " queue is full (maximum " + MAX_QUEUED + ")");
        }

        DispatchTask<T> task = new DispatchTask<T>(nextTaskId.incrementAndGet(), lane, callable, running);
        queue.add(task);
        if (closed && queue.remove(task)) {
            queued.decrementAndGet();
            task.cancelQueued();
            throw new IllegalStateException("main-thread dispatcher stopped while accepting work");
        }
        try {
            return task.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (CancellationException stopped) {
            throw new IllegalStateException("main-thread dispatcher stopped before task " + task.id
                + " completed on the " + lane + " thread", stopped);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException("server-main task failed", cause);
        } catch (TimeoutException timeout) {
            if (queue.remove(task)) queued.decrementAndGet();
            if (task.cancelQueued()) {
                throw new TimeoutException("timed out after " + timeoutMillis + "ms before task "
                    + task.id + " started on the " + lane + " thread; queued work was cancelled");
            }
            if (task.isDone()) return task.get();
            throw new ExecutionStartedTimeoutException(task.id, lane, timeoutMillis);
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

    private static void drain(ConcurrentLinkedQueue<DispatchTask<?>> queue, AtomicInteger queued) {
        for (int i = 0; i < MAX_PER_TICK; i++) {
            DispatchTask<?> task = queue.poll();
            if (task == null) return;
            queued.decrementAndGet();
            if (task.begin()) task.run();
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

    private static void cancel(ConcurrentLinkedQueue<DispatchTask<?>> queue, AtomicInteger queued) {
        DispatchTask<?> task;
        while ((task = queue.poll()) != null) {
            queued.decrementAndGet();
            task.cancelQueued();
        }
    }

    Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("serverQueueDepth", Integer.valueOf(serverQueued.get()));
        result.put("clientQueueDepth", Integer.valueOf(clientQueued.get()));
        result.put("serverRunning", Integer.valueOf(serverRunning.get()));
        result.put("clientRunning", Integer.valueOf(clientRunning.get()));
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

    static final class ExecutionStartedTimeoutException extends TimeoutException {
        private static final long serialVersionUID = 1L;
        final long taskId;
        final String lane;

        ExecutionStartedTimeoutException(long taskId, String lane, long timeoutMillis) {
            super("task " + taskId + " started on the " + lane + " thread but did not finish within "
                + timeoutMillis + "ms; execution may still be running and its result is unknown");
            this.taskId = taskId;
            this.lane = lane;
        }
    }

    private static final class DispatchTask<T> extends FutureTask<T> {
        private static final int QUEUED = 0;
        private static final int RUNNING = 1;
        private static final int CANCELLED = 2;
        private static final int DONE = 3;

        final long id;
        final String lane;
        private final AtomicInteger state = new AtomicInteger(QUEUED);
        private final AtomicInteger running;

        DispatchTask(long id, String lane, Callable<T> callable, AtomicInteger running) {
            super(callable);
            this.id = id;
            this.lane = lane;
            this.running = running;
        }

        boolean begin() {
            if (!state.compareAndSet(QUEUED, RUNNING)) return false;
            running.incrementAndGet();
            return true;
        }

        boolean cancelQueued() {
            if (!state.compareAndSet(QUEUED, CANCELLED)) return false;
            super.cancel(false);
            return true;
        }

        @Override
        protected void done() {
            if (state.getAndSet(DONE) == RUNNING) running.decrementAndGet();
        }
    }
}
