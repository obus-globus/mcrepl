package dev.mcrepl.universal;

import java.lang.reflect.Method;
import java.util.Map;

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

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
