package dev.mcrepl.universal;

import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.management.Attribute;
import javax.management.AttributeList;
import javax.management.DynamicMBean;
import javax.management.MBeanAttributeInfo;
import javax.management.MBeanInfo;
import javax.management.MBeanOperationInfo;
import javax.management.MBeanParameterInfo;
import javax.management.ReflectionException;

/** Process-wide state exposed through a JDK-only DynamicMBean rendezvous. */
public final class Control implements DynamicMBean {
    private static final long LIFECYCLE_EXECUTION_TIMEOUT_MILLIS = 120_000L;

    private final String rendezvous;
    private final Set<String> activationModes = new LinkedHashSet<String>();
    private final MainThreadDispatcher mainThreadDispatcher = new MainThreadDispatcher();
    private final LateMixinManager lateMixinManager = new LateMixinManager(this);
    private final InstalledReplManager installedReplManager =
        new InstalledReplManager(this, lateMixinManager);
    private final ExecutorService lifecycleExecutor = new ThreadPoolExecutor(
        2,
        2,
        0L,
        TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<Runnable>(32),
        new DaemonThreadFactory("mcrepl-lifecycle"),
        new ThreadPoolExecutor.AbortPolicy());
    private final AtomicLong nextLifecycleTaskId = new AtomicLong();
    private final HookManager serverHookManager = new HookManager(HookPlan.serverPlans(), "server-main");
    private final HookManager clientHookManager = new HookManager(HookPlan.clientPlans(), "client-main");
    private volatile Instrumentation instrumentation;
    private volatile ClassLoader activationLoader;
    private volatile HttpExecutionService service;
    private volatile String lastArguments;
    private volatile Map<String, Object> cachedTargetSelection;
    private volatile Replacement replacement;

    Control(String rendezvous) {
        this.rendezvous = rendezvous;
        this.activationLoader = Control.class.getClassLoader();
    }

    /** Records the different-version core this one replaced, for snapshots and attach output. */
    void recordReplacement(Replacement replaced) {
        replacement = replaced;
    }

    public synchronized void activate(
        String mode,
        String arguments,
        Instrumentation suppliedInstrumentation,
        ClassLoader suppliedActivationLoader) {
        installedReplManager.activate();
        if (!mode.isEmpty()) activationModes.add(mode);
        if (arguments != null) lastArguments = arguments;
        if (suppliedInstrumentation != null) instrumentation = suppliedInstrumentation;
        boolean loaderChanged = suppliedActivationLoader != null && suppliedActivationLoader != activationLoader;
        if (suppliedActivationLoader != null && mode.contains("mod")) {
            activationLoader = suppliedActivationLoader;
        }
        if (loaderChanged || mode.contains("mod")) cachedTargetSelection = null;

        mainThreadDispatcher.installRendezvous();

        if (service == null || !service.isRunning()) {
            try {
                HttpExecutionService candidate = new HttpExecutionService(this, AgentOptions.parse(arguments));
                candidate.start();
                service = candidate;
            } catch (Exception failure) {
                throw new IllegalStateException("cannot start local execution service", failure);
            }
        } else {
            service.reconfigure(AgentOptions.parse(arguments));
        }
        System.out.println("[mcrepl] active mode=" + mode + " pid=" + ProcessIds.current()
            + " endpoint=" + service.endpoint() + " instrumentation=" + (instrumentation != null));
    }

    /**
     * Activation can be called from inside a loader entrypoint while that loader still owns
     * non-reentrant initialization state. Keep its cross-class-loader acknowledgement strictly
     * JDK-only: runtime detection and class retransformation belong to explicit later requests.
     */
    private synchronized String activationAcknowledgement() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        result.put("version", Bootstrap.VERSION);
        result.put("protocol", Integer.valueOf(Bootstrap.PROTOCOL));
        result.put("pid", ProcessIds.current());
        result.put("activationModes", activationModes());
        result.put("instrumentation", Boolean.valueOf(instrumentation != null));
        HttpExecutionService current = service;
        if (current != null) result.put("endpoint", current.endpoint());
        return Json.encode(result);
    }

    /**
     * Permanently retires this Control before another version replaces it in the MBean server.
     * A Control already stopped through the endpoint has restored everything and only releases
     * its threads here.
     */
    void retire() {
        if (!installedReplManager.isStopped()) {
            Map<String, Object> restoration = restoreHooksForStop();
            if (!Boolean.TRUE.equals(restoration.get("restorationVerified"))) {
                throw new IllegalStateException("hook restoration failed: " + Json.encode(restoration));
            }
            stopEndpoint();
        }
        lifecycleExecutor.shutdown();
    }

    Map<String, Object> restoreHooksForStop() {
        if (!installedReplManager.beginStopping()) {
            Map<String, Object> busy = new LinkedHashMap<String, Object>();
            busy.put("ok", Boolean.FALSE);
            busy.put("restorationVerified", Boolean.FALSE);
            busy.put("status", "stop-already-in-progress");
            busy.put("installedRepls", installedReplManager.snapshot());
            return busy;
        }
        try {
            return restoreHooksWhileStopping();
        } catch (RuntimeException | Error failure) {
            // A failure that escapes restoration must not wedge the lifecycle in stopping.
            installedReplManager.resumeAfterFailedStop();
            throw failure;
        }
    }

    private Map<String, Object> restoreHooksWhileStopping() {
        boolean replsRestored = stopInstalledRepls();
        if (!replsRestored || !installedReplManager.isEmpty()) {
            installedReplManager.resumeAfterFailedStop();
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("ok", Boolean.FALSE);
            result.put("restorationVerified", Boolean.FALSE);
            result.put("installedRepls", installedReplManager.snapshot());
            result.put("mixins", lateMixinManager.snapshot());
            result.put("serverHook", serverHookManager.snapshot());
            result.put("clientHook", clientHookManager.snapshot());
            return result;
        }
        boolean mixinsRestored = lateMixinManager.stopAll();
        boolean serverRestored = serverHookManager.stop();
        boolean clientRestored = clientHookManager.stop();
        boolean restored = mixinsRestored && serverRestored && clientRestored
            && installedReplManager.isEmpty();
        if (restored) {
            mainThreadDispatcher.close();
        } else {
            installedReplManager.resumeAfterFailedStop();
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.valueOf(restored));
        result.put("restorationVerified", Boolean.valueOf(restored));
        result.put("installedRepls", installedReplManager.snapshot());
        result.put("mixins", lateMixinManager.snapshot());
        result.put("serverHook", serverHookManager.snapshot());
        result.put("clientHook", clientHookManager.snapshot());
        return result;
    }

    synchronized void stopEndpoint() {
        HttpExecutionService current = service;
        service = null;
        if (current != null) current.stop();
        installedReplManager.markStopped();
    }

    public Instrumentation instrumentation() {
        return instrumentation;
    }

    public ClassLoader gameClassLoader() {
        return RuntimeDetector.gameLoader(instrumentation, activationLoader);
    }

    public synchronized List<String> activationModes() {
        return new ArrayList<String>(activationModes);
    }

    InstalledReplManager installedReplManager() {
        return installedReplManager;
    }

    <T> T executeMode(Callable<T> callable, String mode, long timeoutMillis) throws Exception {
        if ("server-main".equals(mode)) return executeServerMain(callable, timeoutMillis);
        if ("client-main".equals(mode)) return executeClientMain(callable, timeoutMillis);
        if ("async".equals(mode)) return callable.call();
        throw new IllegalArgumentException("unsupported execution mode: " + mode);
    }

    <T> T executeLifecycleMode(
        Callable<T> callable,
        String mode,
        long timeoutMillis) throws Exception {
        if (!"async".equals(mode)) return executeMode(callable, mode, timeoutMillis);
        long taskId = nextLifecycleTaskId.incrementAndGet();
        AtomicBoolean started = new AtomicBoolean();
        Future<T> future;
        try {
            future = lifecycleExecutor.submit(new LifecycleCallable<T>(callable, started));
        } catch (RejectedExecutionException saturated) {
            throw new IllegalStateException(
                "async lifecycle queue is full; existing cleanup may be nonterminating",
                saturated);
        }
        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (!started.get()) future.cancel(false);
            throw interrupted;
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException("async lifecycle task failed", cause);
        } catch (TimeoutException timeout) {
            if (!started.get() && future.cancel(false)) {
                throw new TimeoutException("async lifecycle task " + taskId
                    + " did not start within " + timeoutMillis + "ms and was cancelled");
            }
            if (future.isDone()) {
                try {
                    return future.get();
                } catch (ExecutionException failed) {
                    Throwable cause = failed.getCause();
                    if (cause instanceof Exception) throw (Exception) cause;
                    if (cause instanceof Error) throw (Error) cause;
                    throw new IllegalStateException("async lifecycle task failed", cause);
                }
            }
            throw new LifecycleStartedTimeoutException(taskId, timeoutMillis);
        }
    }

    <T> T executeServerMain(Callable<T> callable, long timeoutMillis) throws Exception {
        requireMainLane(serverHookManager, mainThreadDispatcher.hasObservedServerDrain(), "server-main");
        return mainThreadDispatcher.submitServer(callable, timeoutMillis);
    }

    <T> T executeClientMain(Callable<T> callable, long timeoutMillis) throws Exception {
        requireMainLane(clientHookManager, mainThreadDispatcher.hasObservedClientDrain(), "client-main");
        return mainThreadDispatcher.submitClient(callable, timeoutMillis);
    }

    /**
     * An observed loader drain owns the lane. Until one is observed, an available Instrumentation
     * hook is installed even under loader activation, because a loader tick adapter may have failed
     * to register; loader activation alone only permits queueing for a drain that may still begin.
     */
    private void requireMainLane(HookManager hooks, boolean observedDrain, String lane) {
        if (observedDrain) return;
        hooks.refresh(instrumentation);
        if (!hooks.isAvailable() && !hasLoaderModActivation()) {
            throw new IllegalStateException(lane + " execution unavailable: " + hooks.snapshot().get("detail"));
        }
    }

    private synchronized boolean hasLoaderModActivation() {
        for (String mode : activationModes) {
            if (mode.endsWith("-mod")) return true;
        }
        return false;
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        result.put("version", Bootstrap.VERSION);
        result.put("protocol", Integer.valueOf(Bootstrap.PROTOCOL));
        result.put("pid", ProcessIds.current());
        result.put("rendezvous", rendezvous);
        result.put("activationModes", activationModes());
        result.put("instrumentation", Boolean.valueOf(instrumentation != null));
        if (lastArguments != null) result.put("agentArgumentsPresent", Boolean.TRUE);
        Map<String, Object> detection = RuntimeDetector.detect(instrumentation, activationLoader);
        result.putAll(detection);
        Map<String, Object> mainThread = new LinkedHashMap<String, Object>();
        Map<String, Object> serverHook = serverHookManager.snapshot();
        mainThread.put("state", serverHook.get("state"));
        mainThread.put("detail", serverHook.get("detail"));
        mainThread.put("serverMainAvailable", Boolean.valueOf(serverHookManager.isAvailable()));
        mainThread.put("ledger", serverHook.get("ledger"));
        Map<String, Object> clientHook = clientHookManager.snapshot();
        mainThread.put("clientHook", clientHook);
        mainThread.put("clientMainAvailable", Boolean.valueOf(clientHookManager.isAvailable()));
        mainThread.putAll(mainThreadDispatcher.snapshot());
        if (!serverHookManager.isAvailable() && mainThreadDispatcher.hasObservedServerDrain()) {
            mainThread.put("state", "installed-by-loader-mixin");
            mainThread.put("detail", "loader-owned server tick hook");
            mainThread.put("serverMainAvailable", Boolean.TRUE);
        }
        if (!clientHookManager.isAvailable() && mainThreadDispatcher.hasObservedClientDrain()) {
            clientHook.put("state", "installed-by-loader-mixin");
            clientHook.put("detail", "loader-owned client tick hook");
            clientHook.put("available", Boolean.TRUE);
            mainThread.put("clientMainAvailable", Boolean.TRUE);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> target = (Map<String, Object>) result.get("target");
        TargetIdentity.addRuntimeState(
            target,
            serverHook,
            clientHook,
            Boolean.TRUE.equals(mainThread.get("serverMainAvailable")),
            Boolean.TRUE.equals(mainThread.get("clientMainAvailable")),
            mainThreadDispatcher.hasObservedServerDrain(),
            mainThreadDispatcher.hasObservedClientDrain());
        cacheTargetSelection(result);
        result.put("minecraftVersion", target.get("minecraftVersion"));
        result.put("runtimeNamespace", target.get("runtimeNamespace"));
        result.put("mainThread", mainThread);
        result.put("installedRepls", installedReplManager.snapshot());
        result.put("mixins", lateMixinManager.snapshot());
        Replacement replaced = replacement;
        if (replaced != null) result.put("replacedCore", replaced.toMap());
        HttpExecutionService current = service;
        if (current != null) {
            result.put("endpoint", current.endpoint());
            result.put("service", current.snapshot());
        }
        return result;
    }

    synchronized Map<String, Object> targetSelection() {
        Map<String, Object> cached = cachedTargetSelection;
        if (cached != null) return withCapabilities(cached);
        Map<String, Object> detection = RuntimeDetector.detectCompact(instrumentation, activationLoader);
        @SuppressWarnings("unchecked")
        Map<String, Object> target = (Map<String, Object>) detection.get("target");
        Map<String, Object> serverHook = serverHookManager.snapshot();
        Map<String, Object> clientHook = clientHookManager.snapshot();
        TargetIdentity.addRuntimeState(
            target,
            serverHook,
            clientHook,
            serverHookManager.isAvailable(),
            clientHookManager.isAvailable(),
            mainThreadDispatcher.hasObservedServerDrain(),
            mainThreadDispatcher.hasObservedClientDrain());
        cacheTargetSelection(detection);
        cached = cachedTargetSelection;
        return withCapabilities(cached == null ? compactTargetSelection(detection) : cached);
    }

    synchronized Map<String, Object> executionSnapshot() {
        Map<String, Object> result = targetSelection();
        result.put("pid", ProcessIds.current());
        result.put("activationModes", activationModes());
        result.put("instrumentation", Boolean.valueOf(instrumentation != null));
        Map<String, Object> mainThread = new LinkedHashMap<String, Object>();
        Map<String, Object> serverHook = serverHookManager.snapshot();
        Map<String, Object> clientHook = clientHookManager.snapshot();
        mainThread.put("state", serverHook.get("state"));
        mainThread.put("detail", serverHook.get("detail"));
        mainThread.put("serverMainAvailable", Boolean.valueOf(serverHookManager.isAvailable()));
        mainThread.put("ledger", serverHook.get("ledger"));
        mainThread.put("clientHook", clientHook);
        mainThread.put("clientMainAvailable", Boolean.valueOf(clientHookManager.isAvailable()));
        mainThread.putAll(mainThreadDispatcher.snapshot());
        result.put("mainThread", mainThread);
        result.put("mixins", lateMixinManager.snapshot());
        return result;
    }

    private void cacheTargetSelection(Map<String, Object> detection) {
        Map<String, Object> compact = compactTargetSelection(detection);
        if (TargetReadiness.isReady(compact)) cachedTargetSelection = compact;
    }

    private static Map<String, Object> compactTargetSelection(Map<String, Object> detection) {
        @SuppressWarnings("unchecked")
        Map<String, Object> target = (Map<String, Object>) detection.get("target");
        Map<String, Object> compactTarget = new LinkedHashMap<String, Object>();
        compactTarget.put("minecraftVersion", target.get("minecraftVersion"));
        compactTarget.put(
            "minecraftVersionConfidence", target.get("minecraftVersionConfidence"));
        compactTarget.put("loader", target.get("loader"));
        compactTarget.put("distributionSide", target.get("distributionSide"));
        compactTarget.put("runtimeNamespace", target.get("runtimeNamespace"));
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        result.put("protocol", Integer.valueOf(Bootstrap.PROTOCOL));
        result.put("javaFeature", detection.get("javaFeature"));
        result.put("minecraft", detection.get("minecraft"));
        result.put("target", compactTarget);
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> copyTargetSelection(Map<String, Object> source) {
        Map<String, Object> result = new LinkedHashMap<String, Object>(source);
        result.put("target", new LinkedHashMap<String, Object>(
            (Map<String, Object>) source.get("target")));
        return result;
    }

    private Map<String, Object> withCapabilities(Map<String, Object> source) {
        Map<String, Object> result = copyTargetSelection(source);
        result.put("version", Bootstrap.VERSION);
        Replacement replaced = replacement;
        if (replaced != null) result.put("replacedCore", replaced.toMap());
        Map<String, Object> capabilities = new LinkedHashMap<String, Object>();
        capabilities.put("instrumentation", Boolean.valueOf(instrumentation != null));
        capabilities.put("mixinApi", Integer.valueOf(ExecutionRequirements.MIXIN_API_VERSION));
        capabilities.put("managedLifecycle",
            Integer.valueOf(ExecutionRequirements.MANAGED_LIFECYCLE_VERSION));
        result.put("capabilities", capabilities);
        return result;
    }

    private boolean stopInstalledRepls() {
        boolean restored = true;
        for (final InstalledReplManager.Removal removal : installedReplManager.removalsNewestFirst()) {
            try {
                executeLifecycleMode(new Callable<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> call() throws Exception {
                        return installedReplManager.uninstall(removal);
                    }
                }, removal.executionMode, LIFECYCLE_EXECUTION_TIMEOUT_MILLIS);
            } catch (Throwable failure) {
                restored = false;
                System.err.println("[mcrepl] failed to uninstall REPL "
                    + removal.identity + " during stop: " + failure);
            }
        }
        return restored;
    }

    /** A different-version core retired so this one could start, and the REPLs it uninstalled. */
    static final class Replacement {
        final String previousVersion;
        final List<String> removedRepls;

        Replacement(String previousVersion, List<String> removedRepls) {
            this.previousVersion = previousVersion;
            this.removedRepls = removedRepls;
        }

        Map<String, Object> toMap() {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("previousVersion", previousVersion);
            result.put("removedRepls", new ArrayList<String>(removedRepls));
            return result;
        }
    }

    static final class LifecycleStartedTimeoutException extends TimeoutException {
        private static final long serialVersionUID = 1L;
        final long taskId;

        LifecycleStartedTimeoutException(long taskId, long timeoutMillis) {
            super("async lifecycle task " + taskId + " started but did not finish within "
                + timeoutMillis + "ms; cleanup may still be running");
            this.taskId = taskId;
        }
    }

    private static final class LifecycleCallable<T> implements Callable<T> {
        private final Callable<T> delegate;
        private final AtomicBoolean started;

        LifecycleCallable(Callable<T> delegate, AtomicBoolean started) {
            this.delegate = delegate;
            this.started = started;
        }

        @Override
        public T call() throws Exception {
            started.set(true);
            return delegate.call();
        }
    }

    private static final class DaemonThreadFactory implements java.util.concurrent.ThreadFactory {
        private final String prefix;
        private int number;

        DaemonThreadFactory(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public synchronized Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, prefix + '-' + (++number));
            thread.setDaemon(true);
            return thread;
        }
    }

    @Override
    public Object getAttribute(String attribute) {
        if ("Snapshot".equals(attribute)) return Json.encode(snapshot());
        if ("Version".equals(attribute)) return Bootstrap.VERSION;
        return null;
    }

    @Override
    public void setAttribute(Attribute attribute) {
        throw new UnsupportedOperationException("read-only mcREPL MBean");
    }

    @Override
    public AttributeList getAttributes(String[] attributes) {
        AttributeList list = new AttributeList();
        if (attributes != null) {
            for (String attribute : attributes) {
                Object value = getAttribute(attribute);
                if (value != null) list.add(new Attribute(attribute, value));
            }
        }
        return list;
    }

    @Override
    public AttributeList setAttributes(AttributeList attributes) {
        return new AttributeList();
    }

    @Override
    public Object invoke(String actionName, Object[] params, String[] signature) throws ReflectionException {
        if ("activate".equals(actionName)) {
            activate((String) params[0], (String) params[1], (Instrumentation) params[2], (ClassLoader) params[3]);
            return activationAcknowledgement();
        }
        if ("snapshot".equals(actionName)) return Json.encode(snapshot());
        if ("stop".equals(actionName)) {
            retire();
            return "stopped";
        }
        throw new ReflectionException(new NoSuchMethodException(actionName));
    }

    @Override
    public MBeanInfo getMBeanInfo() {
        MBeanAttributeInfo[] attributes = new MBeanAttributeInfo[] {
            new MBeanAttributeInfo("Snapshot", String.class.getName(), "JSON runtime snapshot", true, false, false),
            new MBeanAttributeInfo("Version", String.class.getName(), "mcREPL implementation version", true, false, false)
        };
        MBeanOperationInfo activate = new MBeanOperationInfo(
            "activate",
            "Start or upgrade the process-wide service",
            new MBeanParameterInfo[] {
                new MBeanParameterInfo("mode", String.class.getName(), "activation mode"),
                new MBeanParameterInfo("arguments", String.class.getName(), "agent arguments"),
                new MBeanParameterInfo("instrumentation", Instrumentation.class.getName(), "Instrumentation instance"),
                new MBeanParameterInfo("activationLoader", ClassLoader.class.getName(), "activating entrypoint loader")
            },
            String.class.getName(),
            MBeanOperationInfo.ACTION);
        MBeanOperationInfo snapshot = new MBeanOperationInfo(
            "snapshot", "Return JSON runtime state", null, String.class.getName(), MBeanOperationInfo.INFO);
        MBeanOperationInfo stop = new MBeanOperationInfo(
            "stop", "Stop the local endpoint", null, String.class.getName(), MBeanOperationInfo.ACTION);
        return new MBeanInfo(
            getClass().getName(),
            "mcREPL process control",
            attributes,
            null,
            new MBeanOperationInfo[] { activate, snapshot, stop },
            null);
    }
}
