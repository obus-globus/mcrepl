package dev.mcrepl.universal;

import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

/** Diagnostic record of the one currently published hook transaction. */
final class BaselineLedger {
    private Entry entry;

    synchronized void installed(HookPlan plan, Class<?> target, byte[] baseline, byte[] transformed) {
        entry = new Entry(plan.id, target.getName(), hash(baseline), hash(transformed));
    }

    synchronized void clear() {
        entry = null;
    }

    synchronized Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        if (entry == null) {
            result.put("installed", Boolean.FALSE);
        } else {
            result.put("installed", Boolean.TRUE);
            result.put("plan", entry.plan);
            result.put("target", entry.target);
            result.put("baselineSha256", entry.baselineHash);
            result.put("transformedSha256", entry.transformedHash);
        }
        return result;
    }

    private static String hash(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder text = new StringBuilder(digest.length * 2);
            for (byte value : digest) text.append(String.format("%02x", value & 0xff));
            return text.toString();
        } catch (Exception impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static final class Entry {
        final String plan;
        final String target;
        final String baselineHash;
        final String transformedHash;

        Entry(String plan, String target, String baselineHash, String transformedHash) {
            this.plan = plan;
            this.target = target;
            this.baselineHash = baselineHash;
            this.transformedHash = transformedHash;
        }
    }
}
