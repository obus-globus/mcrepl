package dev.mcrepl.universal;

import java.lang.management.ManagementFactory;

final class ProcessIds {
    private ProcessIds() {}

    static String current() {
        String runtimeName = ManagementFactory.getRuntimeMXBean().getName();
        int at = runtimeName.indexOf('@');
        return at > 0 ? runtimeName.substring(0, at) : runtimeName;
    }
}

