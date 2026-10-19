package dev.mcrepl.universal;

import java.io.File;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.util.Iterator;
import java.util.List;
import java.util.Properties;
import javax.management.InstanceAlreadyExistsException;
import javax.management.MBeanServer;
import javax.management.ObjectName;

/** Java-agent and cross-loader bootstrap. This class intentionally uses JDK-only types. */
public final class Bootstrap {
    public static final String VERSION = BuildVersion.VERSION;
    static final int PROTOCOL = 6;
    static final String OBJECT_NAME = "dev.mcrepl.universal:type=Control";
    static final String FALLBACK_KEY = "dev.mcrepl.universal.control.v1";

    private static volatile Control localFallback;

    private Bootstrap() {}

    public static void premain(String arguments, Instrumentation instrumentation) {
        hideAgentJarFromReportedClasspath();
        activate("premain", arguments, instrumentation);
    }

    public static void agentmain(String arguments, Instrumentation instrumentation) {
        activate("agentmain", arguments, instrumentation);
    }

    /**
     * Java 8 reports a premain JAR as an application-classpath entry. Legacy FML reparses
     * those entries as mods and can then discover an installed copy of the same physical
     * JAR a second time through a differently-shaped path. The agent is already loaded and
     * remains in the system loader search, so removing only its own entry from this advisory
     * property prevents the duplicate candidate without hiding the JAR in the mods directory.
     */
    private static void hideAgentJarFromReportedClasspath() {
        try {
            if (Bootstrap.class.getProtectionDomain() == null
                || Bootstrap.class.getProtectionDomain().getCodeSource() == null) return;
            File agentJar = new File(
                Bootstrap.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getCanonicalFile();
            if (!agentJar.isFile()) return;

            String classpath = System.getProperty("java.class.path");
            if (classpath == null || classpath.isEmpty()) return;
            String[] entries = classpath.split(java.util.regex.Pattern.quote(File.pathSeparator), -1);
            StringBuilder retained = new StringBuilder();
            boolean removed = false;
            for (String entry : entries) {
                if (!entry.isEmpty() && new File(entry).getCanonicalFile().equals(agentJar)) {
                    removed = true;
                    continue;
                }
                if (retained.length() > 0) retained.append(File.pathSeparatorChar);
                retained.append(entry);
            }
            if (removed) System.setProperty("java.class.path", retained.toString());

            hideAgentJarFromSystemSourceEnumeration(agentJar);
        } catch (Throwable ignored) {
            // Classpath sanitizing is a legacy-loader compatibility aid, never a reason to abort premain.
        }
    }

    /**
     * Java 8's application loader captures its URL list before premain. LaunchWrapper reads
     * that list directly, even after java.class.path has been corrected. Removing the URL
     * from the enumeration does not remove its already-created JarLoader, so agent classes
     * remain loadable while FML no longer treats the agent source as another mod candidate.
     */
    private static void hideAgentJarFromSystemSourceEnumeration(File agentJar) throws Exception {
        ClassLoader systemLoader = ClassLoader.getSystemClassLoader();
        Field ucpField = findField(systemLoader.getClass(), "ucp");
        if (ucpField == null) return;
        ucpField.setAccessible(true);
        Object ucp = ucpField.get(systemLoader);
        if (ucp == null) return;

        Field pathField = findField(ucp.getClass(), "path");
        if (pathField == null) return;
        pathField.setAccessible(true);
        Object value = pathField.get(ucp);
        if (!(value instanceof List)) return;

        synchronized (ucp) {
            Iterator<?> urls = ((List<?>) value).iterator();
            while (urls.hasNext()) {
                Object candidate = urls.next();
                if (candidate instanceof URL && "file".equalsIgnoreCase(((URL) candidate).getProtocol())
                    && new File(((URL) candidate).toURI()).getCanonicalFile().equals(agentJar)) {
                    urls.remove();
                }
            }
        }
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    public static void activate(String mode, String arguments, Instrumentation instrumentation) {
        try {
            activateThroughMBean(mode, arguments, instrumentation, Bootstrap.class.getClassLoader());
        } catch (Throwable mbeanFailure) {
            if (!isMBeanUnavailable(mbeanFailure)) {
                if (mbeanFailure instanceof RuntimeException) throw (RuntimeException) mbeanFailure;
                if (mbeanFailure instanceof Error) throw (Error) mbeanFailure;
                throw new IllegalStateException("MBean activation failed", mbeanFailure);
            }
            activateThroughSystemProperties(mode, arguments, instrumentation, Bootstrap.class.getClassLoader());
            System.err.println("[mcrepl] MBean rendezvous unavailable; using process properties fallback: "
                + mbeanFailure);
        }
    }

    private static boolean isMBeanUnavailable(Throwable failure) {
        return failure instanceof SecurityException
            || failure instanceof NoClassDefFoundError
            || failure instanceof ExceptionInInitializerError;
    }

    private static void activateThroughSystemProperties(
        String mode,
        String arguments,
        Instrumentation instrumentation,
        ClassLoader activationLoader) {
        Properties properties = System.getProperties();
        Object control;
        synchronized (properties) {
            control = properties.get(FALLBACK_KEY);
            if (control == null) {
                Control candidate = new Control("system-properties");
                properties.put(FALLBACK_KEY, candidate);
                localFallback = candidate;
                control = candidate;
            }
        }

        if (control instanceof Control) {
            ((Control) control).activate(mode, arguments, instrumentation, activationLoader);
            return;
        }

        try {
            Method activate = control.getClass().getMethod(
                "activate", String.class, String.class, Instrumentation.class, ClassLoader.class);
            activate.invoke(control, mode, arguments, instrumentation, activationLoader);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException("cross-loader fallback activation failed", cause);
        } catch (Exception failure) {
            throw new IllegalStateException(
                "invalid object stored under process rendezvous key " + FALLBACK_KEY + ": "
                    + control.getClass().getName(),
                failure);
        }
    }

    private static void activateThroughMBean(
        String mode,
        String arguments,
        Instrumentation instrumentation,
        ClassLoader activationLoader)
        throws Exception {
        MBeanServer server = ManagementFactory.getPlatformMBeanServer();
        ObjectName name = new ObjectName(OBJECT_NAME);

        if (server.isRegistered(name)) {
            Object installedVersion = server.getAttribute(name, "Version");
            if (!VERSION.equals(String.valueOf(installedVersion))) {
                server.invoke(name, "stop", new Object[0], new String[0]);
                server.unregisterMBean(name);
                System.out.println("[mcrepl] replaced process control version " + installedVersion
                    + " with " + VERSION);
            }
        }

        if (!server.isRegistered(name)) {
            Control candidate = new Control("platform-mbean");
            try {
                server.registerMBean(candidate, name);
                candidate.activate(mode, arguments, instrumentation, activationLoader);
                return;
            } catch (InstanceAlreadyExistsException raced) {
                candidate.stopService();
            }
        }

        server.invoke(
            name,
            "activate",
            new Object[] { mode, arguments, instrumentation, activationLoader },
            new String[] {
                String.class.getName(),
                String.class.getName(),
                Instrumentation.class.getName(),
                ClassLoader.class.getName()
            });
    }
}
