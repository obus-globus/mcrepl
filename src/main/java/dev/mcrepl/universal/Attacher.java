package dev.mcrepl.universal;

import java.io.File;
import java.util.Collections;
import java.util.Map;
import java.util.Properties;

/** Chooses an attach implementation without requiring the injector runtime to contain jdk.attach. */
final class Attacher {
    interface Log {
        void message(String message);
    }

    private Attacher() {}

    static boolean hasJdkAttach() {
        return JdkAttacher.isAvailable();
    }

    static Properties systemProperties(String pid, Log log) throws Exception {
        validatePid(pid);
        if (hasJdkAttach()) {
            try {
                return JdkAttacher.systemProperties(pid);
            } catch (Exception jdkFailure) {
                if (!Jattach.isSupportedPlatform()) throw jdkFailure;
                log.message("JDK Attach could not query the target; retrying through native jattach: "
                    + concise(jdkFailure));
            }
        }
        return Jattach.systemProperties(pid);
    }

    static void loadAgent(
        String pid,
        File agentJar,
        String agentArguments,
        Properties targetProperties,
        Log log)
        throws Exception {
        validatePid(pid);
        boolean crossJava = isCrossJava(targetProperties);
        if (hasJdkAttach() && !crossJava) {
            log.message("attach mechanism=JDK Attach API");
            JdkAttacher.loadAgent(pid, agentJar, agentArguments);
            return;
        }
        if (Jattach.isSupportedPlatform()) {
            log.message("attach mechanism=native jattach"
                + (crossJava ? " (cross-Java attach)" : " (jdk.attach unavailable)"));
            Jattach.loadAgent(pid, agentJar, agentArguments, log);
            return;
        }
        if (hasJdkAttach()) {
            log.message("native jattach is unavailable for this platform; using the JDK Attach API");
            JdkAttacher.loadAgent(pid, agentJar, agentArguments);
            return;
        }
        throw new IllegalStateException(
            "Neither jdk.attach nor a bundled native jattach binary supports "
                + System.getProperty("os.name") + " / " + System.getProperty("os.arch"));
    }

    static Map<String, String> attachableJvms() {
        if (!hasJdkAttach()) return Collections.emptyMap();
        try {
            return JdkAttacher.attachableJvms();
        } catch (Exception ignored) {
            return Collections.emptyMap();
        }
    }

    static boolean isCrossJava(Properties targetProperties) {
        if (targetProperties == null) return false;
        String value = targetProperties.getProperty("java.specification.version");
        if (value == null || value.trim().isEmpty()) return false;
        return RuntimeDetector.javaFeature() != parseJavaFeature(value);
    }

    static int parseJavaFeature(String value) {
        if (value == null || value.trim().isEmpty()) return 8;
        String normalized = value.trim();
        if (normalized.startsWith("1.")) normalized = normalized.substring(2);
        int dot = normalized.indexOf('.');
        if (dot >= 0) normalized = normalized.substring(0, dot);
        int dash = normalized.indexOf('-');
        if (dash >= 0) normalized = normalized.substring(0, dash);
        try {
            return Integer.parseInt(normalized);
        } catch (NumberFormatException ignored) {
            return 8;
        }
    }

    private static void validatePid(String pid) {
        if (pid == null || !pid.matches("[0-9]+")) {
            throw new IllegalArgumentException("PID must contain decimal digits only: " + pid);
        }
    }

    private static String concise(Throwable failure) {
        String message = failure.getMessage();
        return failure.getClass().getSimpleName()
            + (message == null || message.trim().isEmpty() ? "" : ": " + message);
    }
}
