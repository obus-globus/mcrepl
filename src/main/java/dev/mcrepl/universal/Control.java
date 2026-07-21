package dev.mcrepl.universal;

import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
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
    private final String rendezvous;
    private final Set<String> activationModes = new LinkedHashSet<String>();
    private final MainThreadDispatcher mainThreadDispatcher = new MainThreadDispatcher();
    private final HookManager serverHookManager = new HookManager(HookPlan.serverPlans(), "server-main");
    private final HookManager clientHookManager = new HookManager(HookPlan.clientPlans(), "client-main");
    private volatile Instrumentation instrumentation;
    private volatile ClassLoader activationLoader;
    private volatile HttpExecutionService service;
    private volatile String lastArguments;

    Control(String rendezvous) {
        this.rendezvous = rendezvous;
        this.activationLoader = Control.class.getClassLoader();
    }

    public synchronized void activate(
        String mode,
        String arguments,
        Instrumentation suppliedInstrumentation,
        ClassLoader suppliedActivationLoader) {
        if (mode != null && !mode.isEmpty()) activationModes.add(mode);
        if (arguments != null) lastArguments = arguments;
        if (suppliedInstrumentation != null) instrumentation = suppliedInstrumentation;
        if (suppliedActivationLoader != null && (mode == null || mode.contains("mod") || activationLoader == null)) {
            activationLoader = suppliedActivationLoader;
        }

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

    public synchronized void stopService() {
        Map<String, Object> restoration = restoreHooksForStop();
        if (!Boolean.TRUE.equals(restoration.get("restorationVerified"))) {
            throw new IllegalStateException("hook restoration failed: " + Json.encode(restoration));
        }
        stopEndpoint();
    }

    synchronized Map<String, Object> restoreHooksForStop() {
        mainThreadDispatcher.close();
        boolean serverRestored = serverHookManager.stop();
        boolean clientRestored = clientHookManager.stop();
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.valueOf(serverRestored && clientRestored));
        result.put("restorationVerified", Boolean.valueOf(serverRestored && clientRestored));
        result.put("serverHook", serverHookManager.snapshot());
        result.put("clientHook", clientHookManager.snapshot());
        return result;
    }

    synchronized void stopEndpoint() {
        HttpExecutionService current = service;
        service = null;
        if (current != null) current.stop();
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

    <T> T executeServerMain(Callable<T> callable, long timeoutMillis) throws Exception {
        serverHookManager.refresh(instrumentation);
        if (!serverHookManager.isAvailable() && !mainThreadDispatcher.hasObservedServerDrain()
            && !hasLoaderModActivation()) {
            throw new IllegalStateException("server-main execution unavailable: "
                + serverHookManager.snapshot().get("detail"));
        }
        return mainThreadDispatcher.submitServer(callable, timeoutMillis);
    }

    <T> T executeClientMain(Callable<T> callable, long timeoutMillis) throws Exception {
        clientHookManager.refresh(instrumentation);
        if (!clientHookManager.isAvailable() && !mainThreadDispatcher.hasObservedClientDrain()
            && !hasLoaderModActivation()) {
            throw new IllegalStateException("client-main execution unavailable: "
                + clientHookManager.snapshot().get("detail"));
        }
        return mainThreadDispatcher.submitClient(callable, timeoutMillis);
    }

    private synchronized boolean hasLoaderModActivation() {
        for (String mode : activationModes) {
            if (mode.endsWith("-mod")) return true;
        }
        return false;
    }

    public synchronized Map<String, Object> snapshot() {
        // Client distributions load MinecraftServer only when an integrated world starts.
        // Keep discovery truthful after that boundary, even before the first server-main request.
        serverHookManager.refresh(instrumentation);
        clientHookManager.refresh(instrumentation);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        result.put("version", Bootstrap.VERSION);
        result.put("protocol", Integer.valueOf(Bootstrap.PROTOCOL));
        result.put("pid", ProcessIds.current());
        result.put("rendezvous", rendezvous);
        result.put("activationModes", activationModes());
        result.put("instrumentation", Boolean.valueOf(instrumentation != null));
        if (lastArguments != null) result.put("agentArgumentsPresent", Boolean.TRUE);
        result.putAll(RuntimeDetector.detect(instrumentation, activationLoader));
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
        result.put("minecraftVersion", target.get("minecraftVersion"));
        result.put("runtimeNamespace", target.get("runtimeNamespace"));
        result.put("mainThread", mainThread);
        HttpExecutionService current = service;
        if (current != null) {
            result.put("endpoint", current.endpoint());
            result.put("service", current.snapshot());
        }
        return result;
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
            stopService();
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
