package dev.mcrepl.universal;

import java.io.File;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.net.URL;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import javax.management.InstanceAlreadyExistsException;
import javax.management.MBeanServer;
import javax.management.ObjectName;

/**
 * Agent payload and loader-entrypoint bootstrap. Agents reach it through
 * {@code dev.mcrepl.universal.agent.AgentLauncher}, which loads it from the attached JAR in an
 * isolated loader, so its version check always compares the attached build with the running one.
 */
public final class Bootstrap {
    public static final String VERSION = BuildVersion.VERSION;
    static final int PROTOCOL = 6;
    static final String OBJECT_NAME = "dev.mcrepl.universal:type=Control";

    private Bootstrap() {}

    public static void premain(String arguments, Instrumentation instrumentation) {
        hideAgentJarFromReportedClasspath();
        activate("premain", arguments, instrumentation);
    }

    public static void agentmain(String arguments, Instrumentation instrumentation) {
        activate("agentmain", arguments, instrumentation);
    }

    /**
     * Loader entrypoints call this from mod construction. An mcREPL failure is logged instead of
     * propagated, because the loader would otherwise abort the whole game's startup; a later
     * agent attach can still activate the service.
     */
    public static void activateFromLoader(String mode) {
        try {
            activate(mode, null, null);
        } catch (Throwable failure) {
            System.err.println("[mcrepl] " + mode + " activation failed; the game continues without mcREPL:");
            failure.printStackTrace();
        }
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
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("MBean activation failed", failure);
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

        Control.Replacement replacement = null;
        if (server.isRegistered(name)) {
            String installedVersion = String.valueOf(server.getAttribute(name, "Version"));
            if (!VERSION.equals(installedVersion)) {
                replacement = replaceInstalled(server, name, installedVersion);
            }
        }

        if (!server.isRegistered(name)) {
            Control candidate = new Control("platform-mbean");
            try {
                server.registerMBean(candidate, name);
            } catch (InstanceAlreadyExistsException raced) {
                candidate.retire();
                candidate = null;
            }
            if (candidate != null) {
                candidate.recordReplacement(replacement);
                candidate.activate(mode, arguments, instrumentation, activationLoader);
                return;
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

    /**
     * A different mcREPL version owns the process. It is retired first: its resident REPLs are
     * uninstalled and its hooks restored, so the attached version starts from clean game classes.
     */
    private static Control.Replacement replaceInstalled(
        MBeanServer server,
        ObjectName name,
        String installedVersion) throws Exception {
        List<String> removedRepls = installedReplIdentities(
            Json.decodeObject(String.valueOf(server.getAttribute(name, "Snapshot"))));
        server.invoke(name, "stop", new Object[0], new String[0]);
        server.unregisterMBean(name);
        System.out.println("[mcrepl] replaced process control version " + installedVersion
            + " with " + VERSION + (removedRepls.isEmpty() ? ""
                : "; uninstalled its resident REPLs " + removedRepls));
        return new Control.Replacement(installedVersion, removedRepls);
    }

    @SuppressWarnings("unchecked")
    private static List<String> installedReplIdentities(Map<String, Object> snapshot) {
        List<String> identities = new ArrayList<String>();
        Object repls = snapshot.get("installedRepls");
        if (!(repls instanceof Map)) return identities;
        Object installed = ((Map<String, Object>) repls).get("installed");
        if (!(installed instanceof List)) return identities;
        for (Object record : (List<Object>) installed) {
            if (record instanceof Map) identities.add(String.valueOf(((Map<String, Object>) record).get("identity")));
        }
        return identities;
    }
}
