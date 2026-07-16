package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Plain-JVM regression for transformation, schema verification, bridge lookup, and queue draining. */
public final class GateDTransformFixture {
    private static final String TARGET = "dev.mcrepl.universal.fixture.ServerTickFixture";
    private static final String CLIENT_TARGET = "dev.mcrepl.universal.fixture.ClientTickFixture";

    private GateDTransformFixture() {}

    public static void main(String[] arguments) throws Exception {
        byte[] baseline = read(TARGET.replace('.', '/') + ".class");
        HookPlan plan = new HookPlan(
            "fixture-server-tick",
            TARGET,
            "tickServer",
            "(Ljava/util/function/BooleanSupplier;)V");
        byte[] transformed = plan.prepare(baseline);
        StructuralVerifier.verifyMethodBodyOnly(baseline, transformed);

        MainThreadDispatcher dispatcher = new MainThreadDispatcher();
        dispatcher.installRendezvous();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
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
            System.out.println("PASS: Gate D transform fixture server=" + actualThread + " client=" + clientThread);
        } finally {
            worker.shutdownNow();
            dispatcher.close();
        }
    }

    private static byte[] read(String resource) throws Exception {
        InputStream input = GateDTransformFixture.class.getClassLoader().getResourceAsStream(resource);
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
            super(GateDTransformFixture.class.getClassLoader());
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
