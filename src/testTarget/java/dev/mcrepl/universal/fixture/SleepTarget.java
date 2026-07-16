package dev.mcrepl.universal.fixture;

import java.lang.management.ManagementFactory;

/** Plain-JVM stand-in for a launcher-started game with no mcREPL startup arguments. */
public final class SleepTarget {
    private SleepTarget() {}

    public static void main(String[] arguments) throws Exception {
        String runtimeName = ManagementFactory.getRuntimeMXBean().getName();
        String pid = runtimeName.substring(0, runtimeName.indexOf('@'));
        System.out.println("TARGET_READY pid=" + pid);
        System.out.flush();
        long duration = arguments.length == 0 ? 120_000L : Long.parseLong(arguments[0]);
        Thread.sleep(duration);
    }
}

