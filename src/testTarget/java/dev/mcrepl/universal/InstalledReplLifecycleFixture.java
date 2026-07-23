package dev.mcrepl.universal;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Launchless proof of create-only runs, one-shots, cleanup, conflicts, and rollback. */
public final class InstalledReplLifecycleFixture {
    private static int cleanupCalls;

    private InstalledReplLifecycleFixture() {}

    public static void main(String[] arguments) throws Exception {
        Control control = new Control("fixture");
        InstalledReplManager manager = control.installedReplManager();
        Method persistent = InstalledReplLifecycleFixture.class.getDeclaredMethod(
            "persistent", Map.class);
        Method failing = InstalledReplLifecycleFixture.class.getDeclaredMethod(
            "failing", Map.class);
        Method cleanup = InstalledReplLifecycleFixture.class.getDeclaredMethod(
            "uninstall", Map.class);

        InstalledReplManager.RunOutcome installed = manager.run(
            InstalledReplLifecycleFixture.class.getName(),
            "fixture-payload",
            1,
            52,
            InstalledReplLifecycleFixture.class.getClassLoader(),
            InstalledReplLifecycleFixture.class,
            persistent,
            cleanup,
            "async");
        check(installed.installed, "optional cleanup makes the submission resident");
        check("persistent:async".equals(installed.result), "run receives its execution context");
        check(((Number) manager.snapshot().get("count")).intValue() == 1,
            "installed snapshot contains the resident submission");

        boolean conflicted = false;
        try {
            manager.run(
                InstalledReplLifecycleFixture.class.getName(),
                "replacement-payload",
                1,
                52,
                InstalledReplLifecycleFixture.class.getClassLoader(),
                InstalledReplLifecycleFixture.class,
                persistent,
                cleanup,
                "async");
        } catch (InstalledReplManager.AlreadyInstalledException expected) {
            conflicted = true;
        }
        check(conflicted, "default run rejects an installed identity");

        Map<String, Object> removed = manager.uninstall(
            InstalledReplLifecycleFixture.class.getName());
        check("uninstalled".equals(removed.get("status")), "explicit uninstall succeeds");
        check("cleanup:1:async".equals(removed.get("cleanupResult")),
            "explicit uninstall invokes cleanup in the stored mode");
        check(((Number) manager.snapshot().get("count")).intValue() == 0,
            "uninstall releases the installed record");

        Method oneShot = OneShot.class.getDeclaredMethod("run", Map.class);
        for (int attempt = 0; attempt < 2; attempt++) {
            InstalledReplManager.RunOutcome outcome = manager.run(
                OneShot.class.getName(),
                "one-shot-payload",
                1,
                52,
                OneShot.class.getClassLoader(),
                OneShot.class,
                oneShot,
                null,
                "async");
            check(!outcome.installed, "one-shot is not retained");
            check("one-shot:async".equals(outcome.result), "one-shot result");
        }

        boolean failed = false;
        try {
            manager.run(
                InstalledReplLifecycleFixture.class.getName(),
                "failed-payload",
                1,
                52,
                InstalledReplLifecycleFixture.class.getClassLoader(),
                InstalledReplLifecycleFixture.class,
                failing,
                cleanup,
                "async");
        } catch (IllegalStateException expected) {
            check("intentional failure".equals(expected.getMessage()), "failed-run cause");
            failed = true;
        }
        check(failed, "failed run propagates");
        check(cleanupCalls == 2, "failed run invokes cleanup during rollback");
        check(((Number) manager.snapshot().get("count")).intValue() == 0,
            "successful rollback leaves no installed record");

        InstalledReplManager.RunOutcome firstGeneration = manager.run(
            InstalledReplLifecycleFixture.class.getName(),
            "generation-one",
            1,
            52,
            InstalledReplLifecycleFixture.class.getClassLoader(),
            InstalledReplLifecycleFixture.class,
            persistent,
            cleanup,
            "async");
        InstalledReplManager.Removal stale =
            manager.removal(InstalledReplLifecycleFixture.class.getName());
        manager.uninstall(stale);
        InstalledReplManager.RunOutcome secondGeneration = manager.run(
            InstalledReplLifecycleFixture.class.getName(),
            "generation-two",
            1,
            52,
            InstalledReplLifecycleFixture.class.getClassLoader(),
            InstalledReplLifecycleFixture.class,
            persistent,
            cleanup,
            "async");
        check(secondGeneration.generation > firstGeneration.generation,
            "replacement generations increase");
        boolean staleRejected = false;
        try {
            manager.uninstall(stale);
        } catch (InstalledReplManager.StaleGenerationException expected) {
            staleRejected = true;
        }
        check(staleRejected, "stale uninstall cannot remove a newer generation");

        InstalledReplManager.PreparedRun replacement = manager.prepare(
            InstalledReplLifecycleFixture.class.getName(),
            "generation-three",
            1,
            52,
            InstalledReplLifecycleFixture.class.getClassLoader(),
            InstalledReplLifecycleFixture.class,
            persistent,
            cleanup,
            "async",
            true);
        check("async".equals(replacement.previousExecutionMode()),
            "replace retains the predecessor execution lane");
        manager.uninstallPrevious(replacement);
        InstalledReplManager.RunOutcome thirdGeneration = manager.execute(replacement);
        check(thirdGeneration.generation > secondGeneration.generation,
            "atomic replacement commits a new generation");
        manager.uninstall(InstalledReplLifecycleFixture.class.getName());

        final Method blockingRun = Blocking.class.getDeclaredMethod("run", Map.class);
        final Method blockingCleanup = Blocking.class.getDeclaredMethod("uninstall", Map.class);
        final AtomicReference<Throwable> blockingFailure = new AtomicReference<Throwable>();
        Thread blocking = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    manager.run(
                        Blocking.class.getName(),
                        "blocking",
                        1,
                        52,
                        Blocking.class.getClassLoader(),
                        Blocking.class,
                        blockingRun,
                        blockingCleanup,
                        "async");
                } catch (Throwable failure) {
                    blockingFailure.set(failure);
                }
            }
        }, "mcrepl-lifecycle-blocking-fixture");
        blocking.start();
        check(Blocking.RUN_ENTERED.await(5L, TimeUnit.SECONDS), "blocking run entered");
        check(((Number) manager.snapshot().get("count")).intValue() == 1,
            "snapshot remains available while payload run is blocked");
        check(manager.beginStopping(), "first stop attempt exclusively closes admission");
        check(!manager.beginStopping(), "concurrent stop attempt cannot acquire lifecycle ownership");
        Blocking.RELEASE_RUN.countDown();
        check(Blocking.CLEANUP_ENTERED.await(5L, TimeUnit.SECONDS), "rollback cleanup entered");
        check(((Number) manager.snapshot().get("count")).intValue() == 1,
            "snapshot remains available while payload cleanup is blocked");
        Blocking.RELEASE_CLEANUP.countDown();
        blocking.join(5000L);
        check(!blocking.isAlive(), "blocking lifecycle completed");
        check(blockingFailure.get() instanceof InstalledReplManager.ServiceStoppingException,
            "stop admission aborts an in-flight installation before publication");
        check(manager.isEmpty(), "aborted installation leaves no resident record");
        boolean stoppingRejected = false;
        try {
            manager.run(
                OneShot.class.getName(),
                "stopping-one-shot",
                1,
                52,
                OneShot.class.getClassLoader(),
                OneShot.class,
                oneShot,
                null,
                "async");
        } catch (InstalledReplManager.ServiceStoppingException expected) {
            stoppingRejected = true;
        }
        check(stoppingRejected, "stopping lifecycle rejects new runs");
        manager.resumeAfterFailedStop();
        check(!manager.run(
            OneShot.class.getName(),
            "resumed-one-shot",
            1,
            52,
            OneShot.class.getClassLoader(),
            OneShot.class,
            oneShot,
            null,
            "async").installed, "failed stop may safely resume admission");

        final CountDownLatch releaseAsyncCleanup = new CountDownLatch(1);
        final AtomicBoolean asyncCleanupExited = new AtomicBoolean();
        boolean asyncTimedOut = false;
        try {
            control.executeLifecycleMode(new java.util.concurrent.Callable<Object>() {
                @Override
                public Object call() throws Exception {
                    try {
                        releaseAsyncCleanup.await();
                        return "released";
                    } finally {
                        asyncCleanupExited.set(true);
                    }
                }
            }, "async", 25L);
        } catch (Control.LifecycleStartedTimeoutException expected) {
            asyncTimedOut = true;
        }
        check(asyncTimedOut, "started async cleanup has a bounded lifecycle timeout");
        releaseAsyncCleanup.countDown();
        for (int attempt = 0; attempt < 100 && !asyncCleanupExited.get(); attempt++) {
            Thread.sleep(10L);
        }
        check(asyncCleanupExited.get(), "timed-out async cleanup may finish and commit its state");

        System.out.println("PASS: installed REPL lifecycle");
    }

    public static Object persistent(Map<String, Object> context) {
        return "persistent:" + context.get("executionMode");
    }

    public static Object failing(Map<String, Object> context) {
        throw new IllegalStateException("intentional failure");
    }

    public static Object uninstall(Map<String, Object> context) {
        cleanupCalls++;
        return "cleanup:" + cleanupCalls + ':' + context.get("executionMode");
    }

    public static final class OneShot {
        private OneShot() {}

        public static Object run(Map<String, Object> context) {
            return "one-shot:" + context.get("executionMode");
        }
    }

    public static final class Blocking {
        static final CountDownLatch RUN_ENTERED = new CountDownLatch(1);
        static final CountDownLatch RELEASE_RUN = new CountDownLatch(1);
        static final CountDownLatch CLEANUP_ENTERED = new CountDownLatch(1);
        static final CountDownLatch RELEASE_CLEANUP = new CountDownLatch(1);

        private Blocking() {}

        public static Object run(Map<String, Object> context) throws Exception {
            RUN_ENTERED.countDown();
            if (!RELEASE_RUN.await(5L, TimeUnit.SECONDS)) {
                throw new IllegalStateException("fixture did not release blocking run");
            }
            return "blocking-run";
        }

        public static Object uninstall(Map<String, Object> context) throws Exception {
            CLEANUP_ENTERED.countDown();
            if (!RELEASE_CLEANUP.await(5L, TimeUnit.SECONDS)) {
                throw new IllegalStateException("fixture did not release blocking cleanup");
            }
            return "blocking-cleanup";
        }
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
