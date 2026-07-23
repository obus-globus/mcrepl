package dev.mcrepl.universal;

import dev.mcrepl.api.mixin.MixinService;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Owns entry-class-scoped resident submissions and their transactional cleanup. */
final class InstalledReplManager {
    private final Control control;
    private final LateMixinManager mixins;
    private final Map<String, Record> records = new LinkedHashMap<String, Record>();
    private long nextSequence;

    InstalledReplManager(Control control, LateMixinManager mixins) {
        this.control = control;
        this.mixins = mixins;
    }

    synchronized RunOutcome run(
        String identity,
        String payloadSha256,
        int classCount,
        int maximumClassMajor,
        ClassLoader loader,
        Class<?> entryClass,
        Method runMethod,
        Method cleanupMethod,
        String executionMode) throws Exception {
        Record existing = records.get(identity);
        if (existing != null) {
            throw new AlreadyInstalledException(identity, existing.state);
        }

        Map<String, Object> target = installationTarget();
        ScopedMixinService scopedMixins = new ScopedMixinService(identity);
        Object result;
        try {
            result = invokeRun(entryClass, runMethod, context(executionMode, scopedMixins));
        } catch (Throwable runFailure) {
            scopedMixins.close();
            Throwable rollbackFailure = rollback(identity, entryClass, cleanupMethod, executionMode);
            if (rollbackFailure != null) {
                records.put(identity, new Record(
                    ++nextSequence,
                    identity,
                    payloadSha256,
                    classCount,
                    maximumClassMajor,
                    loader,
                    entryClass,
                    cleanupMethod,
                    executionMode,
                    target,
                    "rollback-failed",
                    rollbackFailure));
                runFailure.addSuppressed(rollbackFailure);
            }
            rethrow(runFailure);
            throw new AssertionError("unreachable");
        }
        scopedMixins.close();

        boolean resident = mixins.hasOwner(identity) || cleanupMethod != null;
        if (resident) {
            records.put(identity, new Record(
                ++nextSequence,
                identity,
                payloadSha256,
                classCount,
                maximumClassMajor,
                loader,
                entryClass,
                cleanupMethod,
                executionMode,
                target,
                "installed",
                null));
        }
        return new RunOutcome(result, resident, identity);
    }

    synchronized Map<String, Object> uninstall(String identity) throws Exception {
        Record record = records.get(identity);
        if (record == null) throw new NotInstalledException(identity);
        record.state = "stopping";
        record.lastFailure = null;
        try {
            mixins.removeOwner(identity);
        } catch (Throwable restorationFailure) {
            record.state = "restoration-failed";
            record.lastFailure = restorationFailure;
            rethrow(restorationFailure);
        }

        Object cleanupResult = null;
        try {
            if (record.cleanupMethod != null) {
                cleanupResult = invokeCleanup(record.entryClass, record.cleanupMethod,
                    context(record.executionMode, CleanupMixinService.INSTANCE));
            }
        } catch (Throwable cleanupFailure) {
            record.state = "cleanup-failed";
            record.lastFailure = cleanupFailure;
            rethrow(cleanupFailure);
        }

        records.remove(identity);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        result.put("status", "uninstalled");
        result.put("identity", identity);
        if (record.cleanupMethod != null) {
            result.put("cleanupResult", safeString(cleanupResult));
        }
        return result;
    }

    synchronized String executionMode(String identity) {
        Record record = records.get(identity);
        return record == null ? null : record.executionMode;
    }

    synchronized List<Removal> removalsNewestFirst() {
        List<Record> ordered = new ArrayList<Record>(records.values());
        Collections.reverse(ordered);
        List<Removal> result = new ArrayList<Removal>(ordered.size());
        for (Record record : ordered) {
            result.add(new Removal(record.identity, record.executionMode));
        }
        return result;
    }

    synchronized Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        List<Object> installed = new ArrayList<Object>();
        for (Record record : records.values()) installed.add(record.snapshot());
        result.put("count", Integer.valueOf(installed.size()));
        result.put("installed", installed);
        return result;
    }

    private Throwable rollback(
        String identity,
        Class<?> entryClass,
        Method cleanupMethod,
        String executionMode) {
        Throwable failure = null;
        try {
            mixins.removeOwner(identity);
        } catch (Throwable mixinFailure) {
            failure = mixinFailure;
        }
        if (cleanupMethod != null) {
            try {
                invokeCleanup(entryClass, cleanupMethod,
                    context(executionMode, CleanupMixinService.INSTANCE));
            } catch (Throwable cleanupFailure) {
                if (failure == null) failure = cleanupFailure;
                else failure.addSuppressed(cleanupFailure);
            }
        }
        return failure;
    }

    private Map<String, Object> context(String executionMode, MixinService mixinService) {
        Map<String, Object> context = new LinkedHashMap<String, Object>();
        context.put("instrumentation", control.instrumentation());
        context.put("mixins", mixinService);
        context.put("activationModes", control.activationModes());
        context.put("runtime", control.executionSnapshot());
        context.put("executionMode", executionMode);
        return context;
    }

    private Map<String, Object> installationTarget() {
        Map<String, Object> selection = control.targetSelection();
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("javaFeature", selection.get("javaFeature"));
        Object rawTarget = selection.get("target");
        if (rawTarget instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> target = (Map<String, Object>) rawTarget;
            result.put("target", new LinkedHashMap<String, Object>(target));
        }
        Object rawCapabilities = selection.get("capabilities");
        if (rawCapabilities instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> capabilities = (Map<String, Object>) rawCapabilities;
            result.put("capabilities", new LinkedHashMap<String, Object>(capabilities));
        }
        return result;
    }

    private static Object invokeRun(
        Class<?> entryClass,
        Method method,
        Map<String, Object> context) throws Throwable {
        Object instance = Modifier.isStatic(method.getModifiers())
            ? null : entryClass.getDeclaredConstructor().newInstance();
        try {
            return method.getParameterTypes().length == 0
                ? method.invoke(instance) : method.invoke(instance, context);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static Object invokeCleanup(
        Class<?> entryClass,
        Method method,
        Map<String, Object> context) throws Throwable {
        if (!Modifier.isStatic(method.getModifiers())) {
            throw new IllegalStateException("cleanup method must be static: "
                + entryClass.getName() + ".uninstall(java.util.Map)");
        }
        try {
            return method.invoke(null, context);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private static void rethrow(Throwable failure) throws Exception {
        if (failure instanceof Exception) throw (Exception) failure;
        if (failure instanceof Error) throw (Error) failure;
        throw new IllegalStateException(failure);
    }

    private static String safeString(Object value) {
        try {
            return String.valueOf(value);
        } catch (Throwable failure) {
            return "<toString failed: " + failure.getClass().getName() + '>';
        }
    }

    static final class RunOutcome {
        final Object result;
        final boolean installed;
        final String identity;

        RunOutcome(Object result, boolean installed, String identity) {
            this.result = result;
            this.installed = installed;
            this.identity = identity;
        }
    }

    static final class Removal {
        final String identity;
        final String executionMode;

        Removal(String identity, String executionMode) {
            this.identity = identity;
            this.executionMode = executionMode;
        }
    }

    static final class AlreadyInstalledException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        final String identity;

        AlreadyInstalledException(String identity, String state) {
            super("REPL " + identity + " is already installed (state=" + state
                + "); uninstall it or run with --replace");
            this.identity = identity;
        }
    }

    static final class NotInstalledException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        final String identity;

        NotInstalledException(String identity) {
            super("REPL " + identity + " is not installed");
            this.identity = identity;
        }
    }

    private final class ScopedMixinService implements MixinService {
        private final String ownerId;
        private boolean open = true;

        ScopedMixinService(String ownerId) {
            this.ownerId = ownerId;
        }

        @Override
        public synchronized Object install(Class<?>... definitions) throws Exception {
            if (!open) {
                throw new IllegalStateException(
                    "Mixins may be installed only while the REPL run transaction is active");
            }
            return mixins.install(ownerId, definitions);
        }

        synchronized void close() {
            open = false;
        }
    }

    private static final class CleanupMixinService implements MixinService {
        static final CleanupMixinService INSTANCE = new CleanupMixinService();

        @Override
        public Object install(Class<?>... definitions) {
            throw new IllegalStateException("Mixins cannot be installed during REPL cleanup");
        }
    }

    private static final class Record {
        final long sequence;
        final String identity;
        final String payloadSha256;
        final int classCount;
        final int maximumClassMajor;
        final ClassLoader loader;
        final Class<?> entryClass;
        final Method cleanupMethod;
        final String executionMode;
        final Map<String, Object> target;
        final long installedAtMillis;
        String state;
        Throwable lastFailure;

        Record(
            long sequence,
            String identity,
            String payloadSha256,
            int classCount,
            int maximumClassMajor,
            ClassLoader loader,
            Class<?> entryClass,
            Method cleanupMethod,
            String executionMode,
            Map<String, Object> target,
            String state,
            Throwable lastFailure) {
            this.sequence = sequence;
            this.identity = identity;
            this.payloadSha256 = payloadSha256;
            this.classCount = classCount;
            this.maximumClassMajor = maximumClassMajor;
            this.loader = loader;
            this.entryClass = entryClass;
            this.cleanupMethod = cleanupMethod;
            this.executionMode = executionMode;
            this.target = target;
            this.installedAtMillis = System.currentTimeMillis();
            this.state = state;
            this.lastFailure = lastFailure;
        }

        Map<String, Object> snapshot() {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("sequence", Long.valueOf(sequence));
            result.put("identity", identity);
            result.put("state", state);
            result.put("executionMode", executionMode);
            result.put("payloadSha256", payloadSha256);
            result.put("classCount", Integer.valueOf(classCount));
            result.put("classMajor", Integer.valueOf(maximumClassMajor));
            result.put("cleanup", Boolean.valueOf(cleanupMethod != null));
            result.put("installedAtMillis", Long.valueOf(installedAtMillis));
            result.put("runtime", target);
            if (lastFailure != null) {
                result.put("lastFailure", lastFailure.getClass().getName() + ": "
                    + String.valueOf(lastFailure.getMessage()));
            }
            return result;
        }
    }
}
