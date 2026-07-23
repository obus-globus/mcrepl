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
    private LifecycleState lifecycleState = LifecycleState.RUNNING;

    InstalledReplManager(Control control, LateMixinManager mixins) {
        this.control = control;
        this.mixins = mixins;
    }

    RunOutcome run(
        String identity,
        String payloadSha256,
        int classCount,
        int maximumClassMajor,
        ClassLoader loader,
        Class<?> entryClass,
        Method runMethod,
        Method cleanupMethod,
        String executionMode) throws Exception {
        return execute(prepare(
            identity,
            payloadSha256,
            classCount,
            maximumClassMajor,
            loader,
            entryClass,
            runMethod,
            cleanupMethod,
            executionMode,
            false));
    }

    PreparedRun prepare(
        String identity,
        String payloadSha256,
        int classCount,
        int maximumClassMajor,
        ClassLoader loader,
        Class<?> entryClass,
        Method runMethod,
        Method cleanupMethod,
        String executionMode,
        boolean replace) {
        Map<String, Object> target = installationTarget();
        final Record record;
        final Record previous;
        final String previousState;
        synchronized (this) {
            if (lifecycleState != LifecycleState.RUNNING) throw new ServiceStoppingException();
            previous = records.get(identity);
            if (previous != null) {
                if (!replace) throw new AlreadyInstalledException(identity, previous.state);
                if (!removable(previous.state)) {
                    throw new LifecycleBusyException(identity, previous.state);
                }
                previousState = previous.state;
                previous.state = "replacing";
            } else {
                previousState = null;
            }
            record = new Record(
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
                "installing",
                null);
            if (previous == null) records.put(identity, record);
        }
        return new PreparedRun(record, previous, previousState, runMethod);
    }

    Map<String, Object> uninstallPrevious(PreparedRun prepared) throws Exception {
        Record previous = prepared.previous;
        if (previous == null) return null;
        return removeRecord(previous, prepared);
    }

    RunOutcome execute(PreparedRun prepared) throws Exception {
        synchronized (this) {
            if (prepared.cancelled
                || records.get(prepared.record.identity) != prepared.record
                || !"installing".equals(prepared.record.state)) {
                throw new IllegalStateException(
                    "prepared REPL run is no longer current: " + prepared.record.identity);
            }
        }
        final Record record = prepared.record;
        ScopedMixinService scopedMixins = new ScopedMixinService(record.identity);
        Object result;
        try {
            result = invokeRun(
                record.entryClass,
                prepared.runMethod,
                context(record.executionMode, scopedMixins));
        } catch (Throwable runFailure) {
            scopedMixins.close();
            failInstallation(record, scopedMixins, runFailure);
            throw new AssertionError("unreachable");
        }
        scopedMixins.close();

        if (!beginCommit(record)) {
            ServiceStoppingException stopping = new ServiceStoppingException();
            failInstallation(record, scopedMixins, stopping);
            throw new AssertionError("unreachable");
        }

        try {
            scopedMixins.commit();
        } catch (Throwable publicationFailure) {
            failInstallation(record, scopedMixins, publicationFailure);
            throw new AssertionError("unreachable");
        }

        boolean resident = mixins.hasOwner(record.identity) || record.cleanupMethod != null;
        synchronized (this) {
            requireCurrent(record);
            if (resident) {
                record.state = "installed";
            } else {
                records.remove(record.identity);
            }
        }
        return new RunOutcome(result, resident, record.identity, record.sequence);
    }

    synchronized void cancel(PreparedRun prepared, boolean predecessorMayStillRun) {
        prepared.cancelled = true;
        Record current = records.get(prepared.record.identity);
        if (current == prepared.record && "installing".equals(current.state)) {
            records.remove(current.identity);
        } else if (current != null
            && current == prepared.previous
            && "replacing".equals(current.state)) {
            if (!predecessorMayStillRun) current.state = prepared.previousState;
        }
    }

    Map<String, Object> uninstall(String identity) throws Exception {
        Removal removal = removal(identity);
        if (removal == null) throw new NotInstalledException(identity);
        return uninstall(removal);
    }

    Map<String, Object> uninstall(Removal removal) throws Exception {
        final Record record;
        synchronized (this) {
            record = records.get(removal.identity);
            if (record == null) throw new NotInstalledException(removal.identity);
            if (record.sequence != removal.sequence) {
                throw new StaleGenerationException(
                    removal.identity, removal.sequence, record.sequence);
            }
            if (!removable(record.state)) {
                throw new LifecycleBusyException(removal.identity, record.state);
            }
        }
        return removeRecord(record, null);
    }

    private Map<String, Object> removeRecord(
        Record record,
        PreparedRun replacement) throws Exception {
        synchronized (this) {
            requireCurrent(record);
            if (replacement == null) {
                if (!removable(record.state)) {
                    throw new LifecycleBusyException(record.identity, record.state);
                }
                record.state = "stopping";
            } else if (!"replacing".equals(record.state)) {
                throw new LifecycleBusyException(record.identity, record.state);
            }
            record.lastFailure = null;
        }
        try {
            mixins.removeOwner(record.identity);
        } catch (Throwable restorationFailure) {
            failRemoval(record, "restoration-failed", restorationFailure);
            rethrow(restorationFailure);
        }

        Object cleanupResult = null;
        try {
            if (record.cleanupMethod != null) {
                cleanupResult = invokeCleanup(record.entryClass, record.cleanupMethod,
                    context(record.executionMode, CleanupMixinService.INSTANCE));
            }
        } catch (Throwable cleanupFailure) {
            failRemoval(record, "cleanup-failed", cleanupFailure);
            rethrow(cleanupFailure);
        }

        synchronized (this) {
            requireCurrent(record);
            if (replacement == null || replacement.cancelled) records.remove(record.identity);
            else records.put(record.identity, replacement.record);
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        result.put("status", "uninstalled");
        result.put("identity", record.identity);
        result.put("generation", Long.valueOf(record.sequence));
        if (replacement != null) {
            result.put("replacementGeneration", Long.valueOf(replacement.record.sequence));
        }
        if (record.cleanupMethod != null) {
            result.put("cleanupResult", safeString(cleanupResult));
        }
        return result;
    }

    synchronized Removal removal(String identity) {
        Record record = records.get(identity);
        return record == null ? null
            : new Removal(record.identity, record.sequence, record.executionMode);
    }

    synchronized boolean beginStopping() {
        if (lifecycleState == LifecycleState.STOPPED) {
            throw new IllegalStateException("mcREPL lifecycle is already stopped");
        }
        if (lifecycleState == LifecycleState.STOPPING) return false;
        lifecycleState = LifecycleState.STOPPING;
        return true;
    }

    synchronized void activate() {
        if (lifecycleState == LifecycleState.STOPPING) {
            throw new ServiceStoppingException();
        }
        if (lifecycleState == LifecycleState.STOPPED) lifecycleState = LifecycleState.RUNNING;
    }

    synchronized void resumeAfterFailedStop() {
        if (lifecycleState == LifecycleState.STOPPING) lifecycleState = LifecycleState.RUNNING;
    }

    synchronized void markStopped() {
        lifecycleState = LifecycleState.STOPPED;
    }

    synchronized boolean isEmpty() {
        return records.isEmpty();
    }

    synchronized List<Removal> removalsNewestFirst() {
        List<Record> ordered = new ArrayList<Record>(records.values());
        Collections.reverse(ordered);
        List<Removal> result = new ArrayList<Removal>(ordered.size());
        for (Record record : ordered) {
            result.add(new Removal(record.identity, record.sequence, record.executionMode));
        }
        return result;
    }

    synchronized Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        result.put("lifecycleState", lifecycleState.externalName);
        List<Object> installed = new ArrayList<Object>();
        for (Record record : records.values()) installed.add(record.snapshot());
        result.put("count", Integer.valueOf(installed.size()));
        result.put("installed", installed);
        return result;
    }

    private synchronized boolean beginCommit(Record record) {
        requireCurrent(record);
        if (lifecycleState != LifecycleState.RUNNING) {
            record.state = "rolling-back";
            return false;
        }
        record.state = "committing";
        return true;
    }

    private void failInstallation(
        Record record,
        ScopedMixinService scopedMixins,
        Throwable originalFailure) throws Exception {
        synchronized (this) {
            requireCurrent(record);
            record.state = "rolling-back";
        }
        Throwable rollbackFailure = rollback(record, scopedMixins);
        synchronized (this) {
            requireCurrent(record);
            if (rollbackFailure == null) {
                records.remove(record.identity);
            } else {
                record.state = "rollback-failed";
                record.lastFailure = rollbackFailure;
                originalFailure.addSuppressed(rollbackFailure);
            }
        }
        rethrow(originalFailure);
    }

    private Throwable rollback(Record record, ScopedMixinService scopedMixins) {
        scopedMixins.discard();
        Throwable failure = null;
        try {
            mixins.removeOwner(record.identity);
        } catch (Throwable mixinFailure) {
            failure = mixinFailure;
        }
        if (record.cleanupMethod != null) {
            try {
                invokeCleanup(record.entryClass, record.cleanupMethod,
                    context(record.executionMode, CleanupMixinService.INSTANCE));
            } catch (Throwable cleanupFailure) {
                if (failure == null) failure = cleanupFailure;
                else failure.addSuppressed(cleanupFailure);
            }
        }
        return failure;
    }

    private synchronized void failRemoval(Record record, String state, Throwable failure) {
        requireCurrent(record);
        record.state = state;
        record.lastFailure = failure;
    }

    private synchronized void requireCurrent(Record expected) {
        Record current = records.get(expected.identity);
        if (current != expected) {
            throw new IllegalStateException("REPL lifecycle generation changed unexpectedly for "
                + expected.identity);
        }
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

    private static boolean removable(String state) {
        return "installed".equals(state)
            || "rollback-failed".equals(state)
            || "restoration-failed".equals(state)
            || "cleanup-failed".equals(state);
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

    static final class PreparedRun {
        private final Record record;
        private final Record previous;
        private final String previousState;
        final Method runMethod;
        private boolean cancelled;

        PreparedRun(Record record, Record previous, String previousState, Method runMethod) {
            this.record = record;
            this.previous = previous;
            this.previousState = previousState;
            this.runMethod = runMethod;
        }

        String previousExecutionMode() {
            return previous == null ? null : previous.executionMode;
        }
    }

    static final class RunOutcome {
        final Object result;
        final boolean installed;
        final String identity;
        final long generation;

        RunOutcome(Object result, boolean installed, String identity, long generation) {
            this.result = result;
            this.installed = installed;
            this.identity = identity;
            this.generation = generation;
        }
    }

    static final class Removal {
        final String identity;
        final long sequence;
        final String executionMode;

        Removal(String identity, long sequence, String executionMode) {
            this.identity = identity;
            this.sequence = sequence;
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

    static final class StaleGenerationException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        StaleGenerationException(String identity, long expected, long actual) {
            super("stale lifecycle generation for " + identity + ": expected "
                + expected + ", current " + actual);
        }
    }

    static final class LifecycleBusyException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        LifecycleBusyException(String identity, String state) {
            super("REPL " + identity + " has an in-progress lifecycle operation (state="
                + state + ')');
        }
    }

    static final class ServiceStoppingException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        ServiceStoppingException() {
            super("mcREPL is stopping and is not accepting new executions");
        }
    }

    private final class ScopedMixinService implements MixinService {
        private final String ownerId;
        private final Map<String, Class<?>> definitions = new LinkedHashMap<String, Class<?>>();
        private final List<Runnable> afterInstall = new ArrayList<Runnable>();
        private boolean open = true;

        ScopedMixinService(String ownerId) {
            this.ownerId = ownerId;
        }

        @Override
        public synchronized Object install(Class<?>... supplied) throws Exception {
            return stage(null, supplied);
        }

        @Override
        public synchronized Object installAfter(
            Runnable activation,
            Class<?>... supplied) throws Exception {
            if (activation == null) {
                throw new IllegalArgumentException("after-install callback is null");
            }
            return stage(activation, supplied);
        }

        private Object stage(Runnable activation, Class<?>... supplied) throws Exception {
            if (!open) {
                throw new IllegalStateException(
                    "Mixins may be installed only while the REPL run transaction is active");
            }
            Object report = mixins.stage(supplied);
            Map<String, Class<?>> additions = new LinkedHashMap<String, Class<?>>();
            for (Class<?> definition : supplied) {
                if (definitions.containsKey(definition.getName())
                    || additions.put(definition.getName(), definition) != null) {
                    throw new IllegalArgumentException(
                        "Mixin definition was staged more than once: " + definition.getName());
                }
            }
            definitions.putAll(additions);
            if (activation != null) afterInstall.add(activation);
            return report;
        }

        synchronized void close() {
            open = false;
        }

        synchronized void commit() throws Exception {
            if (definitions.isEmpty()) return;
            mixins.installPrepared(
                ownerId, definitions.values().toArray(new Class<?>[definitions.size()]));
            for (Runnable activation : afterInstall) activation.run();
        }

        synchronized void discard() {
            definitions.clear();
            afterInstall.clear();
        }
    }

    private static final class CleanupMixinService implements MixinService {
        static final CleanupMixinService INSTANCE = new CleanupMixinService();

        @Override
        public Object install(Class<?>... definitions) {
            throw new IllegalStateException("Mixins cannot be installed during REPL cleanup");
        }

        @Override
        public Object installAfter(Runnable activation, Class<?>... definitions) {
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
            result.put("generation", Long.valueOf(sequence));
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

    private enum LifecycleState {
        RUNNING("running"),
        STOPPING("stopping"),
        STOPPED("stopped");

        final String externalName;

        LifecycleState(String externalName) {
            this.externalName = externalName;
        }
    }
}
