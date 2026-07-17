package dev.mcrepl.universal;

import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

/** Diagnostic record of the one currently published hook transaction. */
final class BaselineLedger {
    private Entry entry;

    synchronized void installed(HookPlan plan, Class<?> target, byte[] baseline, byte[] transformed) {
        entry = new Entry(plan.id, target.getName(), hash(baseline), hash(transformed), null);
    }

    synchronized void restored(byte[] restored) {
        if (entry == null) throw new IllegalStateException("no hook transaction is installed");
        entry = new Entry(entry.plan, entry.target, entry.baselineHash, entry.transformedHash, hash(restored));
    }

    synchronized void clear() {
        entry = null;
    }

    synchronized Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        if (entry == null) {
            result.put("installed", Boolean.FALSE);
        } else {
            result.put("installed", Boolean.valueOf(entry.restoredHash == null));
            result.put("transactionPresent", Boolean.TRUE);
            result.put("plan", entry.plan);
            result.put("target", entry.target);
            result.put("baselineSha256", entry.baselineHash);
            result.put("transformedSha256", entry.transformedHash);
            result.put("restored", Boolean.valueOf(entry.restoredHash != null));
            if (entry.restoredHash != null) {
                result.put("restoredSha256", entry.restoredHash);
                result.put("restoredEqualsInstallInput", Boolean.valueOf(
                    entry.baselineHash.equals(entry.restoredHash)));
            }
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
        final String restoredHash;

        Entry(String plan, String target, String baselineHash, String transformedHash, String restoredHash) {
            this.plan = plan;
            this.target = target;
            this.baselineHash = baselineHash;
            this.transformedHash = transformedHash;
            this.restoredHash = restoredHash;
        }
    }
}
