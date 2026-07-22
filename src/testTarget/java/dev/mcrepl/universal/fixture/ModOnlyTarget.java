package dev.mcrepl.universal.fixture;

import dev.mcrepl.universal.Bootstrap;
import java.lang.management.ManagementFactory;

/** Plain-JVM mod-only stand-in used to prove automatic on-demand agent upgrade. */
public final class ModOnlyTarget {
    private ModOnlyTarget() {}

    public static void main(String[] arguments) throws Exception {
        Bootstrap.activate("fixture-mod", "port=0", null);
        String runtimeName = ManagementFactory.getRuntimeMXBean().getName();
        String pid = runtimeName.substring(0, runtimeName.indexOf('@'));
        System.out.println("TARGET_READY pid=" + pid);
        System.out.flush();
        LateMixinTarget target = new LateMixinTarget();
        long deadline = System.currentTimeMillis()
            + (arguments.length == 0 ? 120_000L : Long.parseLong(arguments[0]));
        while (System.currentTimeMillis() < deadline) {
            target.pulse(1);
            Thread.sleep(10L);
        }
    }
}
