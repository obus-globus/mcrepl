package dev.mcrepl.universal;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.List;
import java.util.Map;

/** CLI-owned on-demand upgrade from a loader-only endpoint to the existing agent-capable core. */
final class CapabilityNegotiation {
    private CapabilityNegotiation() {}

    static Map<String, Object> ensure(
        String pid,
        ExecutionRequirements requirements,
        Map<String, Object> targetInfo) throws Exception {
        List<String> missing = requirements.missingFrom(targetInfo);
        if (missing.isEmpty()) return targetInfo;
        if (missing.size() == 1 && "instrumentation".equals(missing.get(0))) {
            File lockFile = new File(Discovery.file(pid).getParentFile(), pid + ".upgrade.lock");
            RandomAccessFile opened = new RandomAccessFile(lockFile, "rw");
            try {
                FileChannel channel = opened.getChannel();
                try {
                    FileLock lock = channel.lock();
                    try {
                        Map<String, Object> current = Json.decodeObject(
                            Main.request(pid, "GET", "/target", null));
                        if (requirements.missingFrom(current).isEmpty()) return current;
                        System.err.println("[mcrepl] submission requires post-load transformation; "
                            + "upgrading mod-only target " + pid + " with the Java agent");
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
        throw new IllegalStateException("target cannot execute submission: missing " + missing);
    }
}
