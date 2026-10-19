package dev.mcrepl.universal.agent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Stable Java-agent entry stub named by Premain-Class and Agent-Class.
 *
 * <p>Every attach appends its JAR to the system class loader, which defines a class name only
 * once per JVM: a later JAR can never replace a class that an earlier mcREPL JAR already
 * supplied. This stub therefore owns a name that only it uses and is itself shared by every later
 * attach. It must never be renamed, must never reference any other mcREPL class, and its
 * argument contract must stay compatible forever. It loads the payload from the attached JAR in a
 * fresh child-first loader, so {@code dev.mcrepl.universal.Bootstrap} and everything it uses come
 * from that JAR, never from an older copy already defined by the system loader.
 *
 * <p>A stub defined by an older JAR cannot know which JAR the current attach appended, so the
 * attaching CLI names its build with the {@value #PAYLOAD_OPTION} agent option, and the payload is
 * the last system-classpath JAR whose {@value #PAYLOAD_VERSION_RESOURCE} resource holds that
 * version. A version stays short where a path would not: native attach on Windows truncates the
 * whole option string at 259 characters. Without the option, as for {@code -javaagent}, the
 * payload is the JAR that defined this stub.
 */
public final class AgentLauncher {
    private static final String PAYLOAD_OPTION = "payload";
    private static final String PAYLOAD_VERSION_RESOURCE = "META-INF/mcrepl/payload-version";
    private static final String PAYLOAD_CLASS = "dev.mcrepl.universal.Bootstrap";

    private AgentLauncher() {}

    public static void premain(String arguments, Instrumentation instrumentation) throws Exception {
        launch("premain", arguments, instrumentation);
    }

    public static void agentmain(String arguments, Instrumentation instrumentation) throws Exception {
        launch("agentmain", arguments, instrumentation);
    }

    private static void launch(String entry, String arguments, Instrumentation instrumentation)
        throws Exception {
        ClassLoader payloadLoader = new PayloadLoader(payloadJar(arguments));
        Method method = Class.forName(PAYLOAD_CLASS, true, payloadLoader)
            .getMethod(entry, String.class, Instrumentation.class);
        try {
            method.invoke(null, arguments, instrumentation);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw failure;
        }
    }

    private static URL payloadJar(String arguments) throws IOException {
        String version = payloadVersion(arguments);
        if (version == null) return AgentLauncher.class.getProtectionDomain().getCodeSource().getLocation();
        // The JVM appended the attached JAR last, so the last JAR naming this version is it.
        URL selected = null;
        Enumeration<URL> markers = ClassLoader.getSystemClassLoader().getResources(PAYLOAD_VERSION_RESOURCE);
        while (markers.hasMoreElements()) {
            URL marker = markers.nextElement();
            if (version.equals(read(marker))) selected = marker;
        }
        if (selected == null) {
            throw new IOException("no attached JAR provides mcREPL payload version " + version);
        }
        JarURLConnection connection = (JarURLConnection) selected.openConnection();
        return connection.getJarFileURL();
    }

    private static String payloadVersion(String arguments) {
        if (arguments == null) return null;
        for (String entry : arguments.split(",")) {
            String option = entry.trim();
            if (option.startsWith(PAYLOAD_OPTION + "=")) return option.substring(PAYLOAD_OPTION.length() + 1);
        }
        return null;
    }

    private static String read(URL resource) throws IOException {
        URLConnection connection = resource.openConnection();
        connection.setUseCaches(false);
        InputStream input = connection.getInputStream();
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[256];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8).trim();
        } finally {
            input.close();
        }
    }

    /**
     * Child-first for classes and resources the payload JAR contains, so stale mcREPL copies in
     * the system loader stay invisible; everything else, including the target application's own
     * classes, still resolves through the system loader.
     */
    private static final class PayloadLoader extends URLClassLoader {
        PayloadLoader(URL jar) {
            super(new URL[] { jar }, ClassLoader.getSystemClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null && !name.startsWith("java.")) {
                    try {
                        loaded = findClass(name);
                    } catch (ClassNotFoundException notInPayload) {
                        // Delegate below.
                    }
                }
                if (loaded == null) return super.loadClass(name, resolve);
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }

        @Override
        public URL getResource(String name) {
            URL own = findResource(name);
            return own != null ? own : super.getResource(name);
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            List<URL> result = new ArrayList<URL>(Collections.list(findResources(name)));
            ClassLoader parent = getParent();
            if (parent != null) result.addAll(Collections.list(parent.getResources(name)));
            return Collections.enumeration(result);
        }
    }
}
