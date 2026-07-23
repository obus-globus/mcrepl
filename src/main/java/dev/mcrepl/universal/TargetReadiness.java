package dev.mcrepl.universal;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Decides when a runtime identity is safe to use for target-specific bundle selection. */
final class TargetReadiness {
    static final long BUNDLE_WAIT_MILLIS = 30_000L;
    private static final long POLL_MILLIS = 200L;

    interface Source {
        Map<String, Object> target() throws Exception;
    }

    private TargetReadiness() {}

    static boolean isReady(Map<String, Object> selection) {
        return missing(selection).isEmpty();
    }

    static Map<String, Object> await(
        Map<String, Object> initial,
        Source source,
        long timeoutMillis) throws Exception {
        Map<String, Object> current = initial;
        long timeoutNanos = timeoutMillis <= 0L
            ? 0L : timeoutMillis * 1_000_000L;
        long started = System.nanoTime();
        while (!isReady(current)) {
            long elapsed = System.nanoTime() - started;
            if (elapsed >= timeoutNanos) {
                throw new TargetNotReadyException(timeoutMillis, current, missing(current));
            }
            long remainingMillis = Math.max(
                1L, (timeoutNanos - elapsed + 999_999L) / 1_000_000L);
            Thread.sleep(Math.min(POLL_MILLIS, remainingMillis));
            current = source.target();
        }
        return current;
    }

    @SuppressWarnings("unchecked")
    static List<String> missing(Map<String, Object> selection) {
        List<String> missing = new ArrayList<String>();
        if (selection == null) {
            missing.add("target");
            return missing;
        }
        Object rawTarget = selection.get("target");
        if (!(rawTarget instanceof Map)) {
            missing.add("target");
            return missing;
        }
        Map<String, Object> target = (Map<String, Object>) rawTarget;
        if (!known(target.get("minecraftVersion"))) missing.add("minecraftVersion");
        if (!"authoritative".equals(target.get("minecraftVersionConfidence"))) {
            missing.add("minecraftVersionConfidence");
        }
        String loader = lower(target.get("loader"));
        boolean loaderRuntime = "fabric".equals(loader)
            || "legacy-fabric".equals(loader)
            || "forge".equals(loader)
            || "neoforge".equals(loader);
        if (!"vanilla".equals(loader) && !loaderRuntime) {
            missing.add("loader");
        }
        // A recognized loader runtime is itself definitive Minecraft evidence. Vanilla has
        // no such authority, so a merely loadable SharedConstants must not make it ready.
        if (!loaderRuntime && !Boolean.TRUE.equals(selection.get("minecraft"))) {
            missing.add("minecraft");
        }
        String side = lower(target.get("distributionSide"));
        if (!"client".equals(side) && !"dedicated-server".equals(side)) {
            missing.add("distributionSide");
        }
        String namespace = text(target.get("runtimeNamespace"));
        if (namespace == null || hasUnknownComponent(namespace)) {
            missing.add("runtimeNamespace");
        }
        return missing;
    }

    private static boolean known(Object value) {
        String text = text(value);
        return text != null && !"unknown".equalsIgnoreCase(text);
    }

    private static String lower(Object value) {
        String text = text(value);
        return text == null ? null : text.toLowerCase(Locale.ROOT);
    }

    private static String text(Object value) {
        if (!(value instanceof String)) return null;
        String result = ((String) value).trim();
        return result.isEmpty() ? null : result;
    }

    private static boolean hasUnknownComponent(String namespace) {
        for (String component : namespace.split(":", -1)) {
            if (component.isEmpty() || "unknown".equalsIgnoreCase(component)) return true;
        }
        return false;
    }

    static final class TargetNotReadyException extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        TargetNotReadyException(
            long timeoutMillis,
            Map<String, Object> lastObservation,
            List<String> missing) {
            super("target-not-ready after " + timeoutMillis + "ms; missing=" + missing
                + "; last=" + Json.encode(lastObservation));
        }
    }
}
