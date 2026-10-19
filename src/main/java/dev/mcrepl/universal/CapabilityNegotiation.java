package dev.mcrepl.universal;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * CLI-owned on-demand upgrade of a target that cannot run a submission. Attaching this CLI's agent
 * supplies Instrumentation to a same-version core, or replaces a different-version core outright,
 * which uninstalls that core's resident REPLs.
 */
final class CapabilityNegotiation {
    private CapabilityNegotiation() {}

    static Map<String, Object> ensure(
        String pid,
        ExecutionRequirements requirements,
        Map<String, Object> targetInfo) throws Exception {
        List<String> missing = requirements.missingFrom(targetInfo);
        if (missing.isEmpty()) return targetInfo;
        requireUpgradable(missing, targetInfo);
        File lockFile = new File(Discovery.file(pid).getParentFile(), pid + ".upgrade.lock");
        RandomAccessFile opened = new RandomAccessFile(lockFile, "rw");
        try {
            FileChannel channel = opened.getChannel();
            try {
                FileLock lock = channel.lock();
                try {
                    Map<String, Object> current = Json.decodeObject(
                        Main.request(pid, "GET", "/target", null));
                    missing = requirements.missingFrom(current);
                    if (missing.isEmpty()) return current;
                    requireUpgradable(missing, current);
                    if (isSameVersion(current)) {
                        System.err.println("[mcrepl] submission requires post-load transformation; "
                            + "upgrading mod-only target " + pid + " with the Java agent");
                    } else {
                        warnReplacement(pid, current, missing);
                    }
                    Main.attach(pid, Main.CONSOLE_PROGRESS);
                    Map<String, Object> refreshed = Json.decodeObject(
                        Main.request(pid, "GET", "/target", null));
                    List<String> stillMissing = requirements.missingFrom(refreshed);
                    if (!stillMissing.isEmpty()) {
                        throw new IllegalStateException(
                            "target remains incompatible after agent upgrade: missing " + stillMissing);
                    }
                    return refreshed;
                } finally {
                    lock.release();
                }
            } finally {
                channel.close();
            }
        } finally {
            opened.close();
        }
    }

    /** A same-version core can only lack Instrumentation; any other gap needs this CLI's core. */
    private static void requireUpgradable(List<String> missing, Map<String, Object> target) {
        if (!isSameVersion(target)) return;
        if (missing.size() == 1 && "instrumentation".equals(missing.get(0))) return;
        throw new IllegalStateException("target cannot execute submission: missing " + missing);
    }

    private static boolean isSameVersion(Map<String, Object> target) {
        return Bootstrap.VERSION.equals(target.get("version"));
    }

    @SuppressWarnings("unchecked")
    private static void warnReplacement(String pid, Map<String, Object> target, List<String> missing)
        throws Exception {
        Object version = target.get("version");
        List<String> resident = new ArrayList<String>();
        Map<String, Object> installed = Json.decodeObject(Main.request(pid, "GET", "/installed", null));
        Object records = installed.get("installed");
        if (records instanceof List) {
            for (Object record : (List<Object>) records) {
                if (record instanceof Map) resident.add(String.valueOf(((Map<String, Object>) record).get("identity")));
            }
        }
        System.err.println("[mcrepl] target " + pid + " runs mcREPL " + (version == null ? "(unknown version)" : version)
            + " and lacks " + missing + "; replacing it with " + Bootstrap.VERSION
            + (resident.isEmpty() ? "" : ", which uninstalls its resident REPLs " + resident));
    }
}
