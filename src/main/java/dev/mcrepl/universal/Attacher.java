package dev.mcrepl.universal;

import java.io.File;
import java.util.Collections;
import java.util.Map;

/** Chooses an attach implementation without requiring the injector runtime to contain jdk.attach. */
final class Attacher {
    interface Log {
        void message(String message);
    }

    private Attacher() {}

    static boolean hasJdkAttach() {
        return JdkAttacher.isAvailable();
    }

    static void loadAgent(
        String pid,
        File agentJar,
        String agentArguments,
        Log log)
        throws Exception {
        validatePid(pid);
        if (hasJdkAttach()) {
            log.message("attach mechanism=JDK Attach API");
            try {
                JdkAttacher.loadAgent(pid, agentJar, agentArguments);
                return;
            } catch (Exception jdkFailure) {
                if (!Jattach.isSupportedPlatform()) throw jdkFailure;
                log.message("JDK Attach failed; retrying through native jattach: "
                    + concise(jdkFailure));
            }
        }
        if (Jattach.isSupportedPlatform()) {
            log.message("attach mechanism=native jattach (jdk.attach unavailable or failed)");
            Jattach.loadAgent(pid, agentJar, agentArguments, log);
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
