package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Plain-JVM regression for transformation, schema verification, bridge lookup, and queue draining. */
public final class TickHookTransformFixture {
    private static final String TARGET = "dev.mcrepl.universal.fixture.ServerTickFixture";
    private static final String CLIENT_TARGET = "dev.mcrepl.universal.fixture.ClientTickFixture";

    private TickHookTransformFixture() {}

    public static void main(String[] arguments) throws Exception {
        byte[] baseline = read(TARGET.replace('.', '/') + ".class");
        HookPlan plan = new HookPlan(
            "fixture-server-tick",
            TARGET,
            "tickServer",
            "(Ljava/util/function/BooleanSupplier;)V");
        byte[] transformed = plan.prepare(baseline);
        StructuralVerifier.verifyMethodBodyOnly(baseline, transformed);
        if (!plan.hasBridgeCall(transformed)) throw new AssertionError("server bridge call was not injected");
        if (!Arrays.equals(transformed, plan.prepare(transformed))) {
            throw new AssertionError("hook preparation is not idempotent");
        }

        MainThreadDispatcher dispatcher = new MainThreadDispatcher();
        dispatcher.installRendezvous();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            verifyTimeoutSemantics(dispatcher, worker);
            Future<String> result = worker.submit(new Callable<String>() {
                @Override
                public String call() throws Exception {
                    return dispatcher.submitServer(new Callable<String>() {
                        @Override
                        public String call() {
                            return Thread.currentThread().getName();
                        }
                    }, 5_000L);
                }
            });

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2L);
            while (((Number) dispatcher.snapshot().get("serverQueueDepth")).intValue() == 0
                && System.nanoTime() < deadline) {
                Thread.sleep(5L);
            }

            Class<?> fixture = new ChildFirstLoader(TARGET, transformed).loadClass(TARGET);
            Object instance = fixture.getDeclaredConstructor().newInstance();
            Method invokeTick = fixture.getMethod("invokeTick");
            String expectedThread = Thread.currentThread().getName();
            invokeTick.invoke(instance);
            String actualThread = result.get(2L, TimeUnit.SECONDS);
            if (!expectedThread.equals(actualThread)) {
                throw new AssertionError("queued task ran on " + actualThread + ", expected " + expectedThread);
            }
            byte[] clientBaseline = read(CLIENT_TARGET.replace('.', '/') + ".class");
            HookPlan clientPlan = new HookPlan(
                "fixture-client-tick",
                CLIENT_TARGET,
                "tick",
                "()V",
                "drainClient");
            byte[] clientTransformed = clientPlan.prepare(clientBaseline);
            StructuralVerifier.verifyMethodBodyOnly(clientBaseline, clientTransformed);
            Future<String> clientResult = worker.submit(new Callable<String>() {
                @Override
                public String call() throws Exception {
                    return dispatcher.submitClient(new Callable<String>() {
                        @Override
                        public String call() {
                            return Thread.currentThread().getName();
                        }
                    }, 5_000L);
                }
            });
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2L);
            while (((Number) dispatcher.snapshot().get("clientQueueDepth")).intValue() == 0
                && System.nanoTime() < deadline) {
                Thread.sleep(5L);
            }
            Class<?> clientFixture = new ChildFirstLoader(CLIENT_TARGET, clientTransformed).loadClass(CLIENT_TARGET);
            Object clientInstance = clientFixture.getDeclaredConstructor().newInstance();
            clientFixture.getMethod("invokeTick").invoke(clientInstance);
            String clientThread = clientResult.get(2L, TimeUnit.SECONDS);
            if (!expectedThread.equals(clientThread)) {
                throw new AssertionError("client task ran on " + clientThread + ", expected " + expectedThread);
            }
            System.out.println("PASS: tick-hook transform fixture server=" + actualThread + " client=" + clientThread);
        } finally {
            worker.shutdownNow();
            dispatcher.close();
        }
    }

    private static void verifyTimeoutSemantics(
        final MainThreadDispatcher dispatcher,
        ExecutorService worker) throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        Future<String> submitter = worker.submit(new Callable<String>() {
            @Override
            public String call() throws Exception {
                try {
                    dispatcher.submitServer(new Callable<String>() {
                        @Override
                        public String call() throws Exception {
                            started.countDown();
                            release.await();
                            return "late-result";
                        }
                    }, 100L);
                    throw new AssertionError("running task unexpectedly finished before timeout");
                } catch (MainThreadDispatcher.ExecutionStartedTimeoutException expected) {
                    return expected.getMessage();
                }
            }
        });
        waitForQueue(dispatcher, "serverQueueDepth");
        Thread gameThread = new Thread(new Runnable() {
            @Override
            public void run() {
                dispatcher.drainServer();
            }
        }, "fixture-running-server");
        gameThread.start();
        if (!started.await(2L, TimeUnit.SECONDS)) throw new AssertionError("running task did not start");
        String timeout = submitter.get(2L, TimeUnit.SECONDS);
        if (timeout.indexOf("result is unknown") < 0) {
            throw new AssertionError("running timeout was not reported truthfully: " + timeout);
        }
        if (((Number) dispatcher.snapshot().get("serverRunning")).intValue() != 1) {
            throw new AssertionError("running task was not exposed in dispatcher diagnostics");
        }
        release.countDown();
        gameThread.join(2_000L);
        if (gameThread.isAlive()) throw new AssertionError("released running task did not finish");

        final AtomicBoolean invoked = new AtomicBoolean();
        try {
            dispatcher.submitServer(new Callable<String>() {
                @Override
                public String call() {
                    invoked.set(true);
                    return "unexpected";
                }
            }, 50L);
            throw new AssertionError("queued task unexpectedly finished");
        } catch (TimeoutException expected) {
            if (expected instanceof MainThreadDispatcher.ExecutionStartedTimeoutException) {
                throw new AssertionError("queued timeout was misclassified as running", expected);
            }
        }
        dispatcher.drainServer();
        if (invoked.get()) throw new AssertionError("timed-out queued task executed later");
    }

    private static void waitForQueue(MainThreadDispatcher dispatcher, String field) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2L);
        while (((Number) dispatcher.snapshot().get(field)).intValue() == 0
            && System.nanoTime() < deadline) Thread.sleep(5L);
        if (((Number) dispatcher.snapshot().get(field)).intValue() == 0) {
            throw new AssertionError("dispatcher queue did not receive fixture task");
        }
    }

    private static byte[] read(String resource) throws Exception {
        InputStream input = TickHookTransformFixture.class.getClassLoader().getResourceAsStream(resource);
        if (input == null) throw new IllegalStateException("missing fixture resource " + resource);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            return output.toByteArray();
        } finally {
            input.close();
        }
    }

    private static final class ChildFirstLoader extends ClassLoader {
        private final String targetName;
        private final byte[] transformed;

        ChildFirstLoader(String targetName, byte[] transformed) {
            super(TickHookTransformFixture.class.getClassLoader());
            this.targetName = targetName;
            this.transformed = transformed;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null && targetName.equals(name)) {
                    loaded = defineClass(name, transformed, 0, transformed.length);
                }
                if (loaded == null) loaded = super.loadClass(name, false);
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }
    }
}
