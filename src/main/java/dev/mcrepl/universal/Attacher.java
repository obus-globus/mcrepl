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
        String arguments = withPayloadVersion(agentArguments);
        if (hasJdkAttach()) {
            log.message("attach mechanism=JDK Attach API");
            try {
                JdkAttacher.loadAgent(pid, agentJar, arguments);
                return;
            } catch (Exception jdkFailure) {
                if (isJava8LoadSuccess(jdkFailure)) {
                    log.message("JDK Attach misread the Java 8 target's success reply; agent loaded");
                    return;
                }
                // These report that the target already loaded the JAR and ran agentmain; native
                // attach would only run it a second time and hide the real failure.
                if (!Jattach.isSupportedPlatform() || agentAlreadyRan(jdkFailure)) throw jdkFailure;
                log.message("JDK Attach failed; retrying through native jattach: "
                    + concise(jdkFailure));
            }
        }
        if (Jattach.isSupportedPlatform()) {
            log.message("attach mechanism=native jattach (jdk.attach unavailable or failed)");
            Jattach.loadAgent(pid, agentJar, arguments, log);
            return;
        }
        throw new IllegalStateException(
            "Neither jdk.attach nor a bundled native jattach binary supports "
                + System.getProperty("os.name") + " / " + System.getProperty("os.arch"));
    }

    /**
     * Names this build for the stable agent stub, which may have been defined by an older mcREPL
     * JAR in the target and so cannot locate the attached one itself. It comes first so a
     * truncated option string can never lose it.
     */
    private static String withPayloadVersion(String agentArguments) {
        String option = "payload=" + Bootstrap.VERSION;
        return agentArguments == null || agentArguments.isEmpty() ? option : option + "," + agentArguments;
    }

    /**
     * A Java 9+ Attach API expects "return code: N" after a load, but a Java 8 target replies with
     * the bare number, which surfaces as an AgentLoadException ending in that number. Zero is the
     * agent's success code.
     */
    static boolean isJava8LoadSuccess(Exception failure) {
        return "com.sun.tools.attach.AgentLoadException".equals(failure.getClass().getName())
            && String.valueOf(failure.getMessage()).trim().matches("(?s)(.*\\D)?0");
    }

    private static boolean agentAlreadyRan(Exception failure) {
        String name = failure.getClass().getName();
        return "com.sun.tools.attach.AgentInitializationException".equals(name)
            || "com.sun.tools.attach.AgentLoadException".equals(name);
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
