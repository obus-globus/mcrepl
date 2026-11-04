package fixture;

/**
 * Occupies an async execution worker until the target exits. Every execution is a lifecycle
 * transaction keyed by its entry class, so {@link Second} gives a concurrent second submission
 * its own identity.
 */
public final class BlockingSnippet {
    private BlockingSnippet() {}

    public static String run() {
        try {
            Thread.sleep(120_000L);
            return "unexpected-timeout";
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }

    /** Self-contained: only this class file is submitted. */
    public static final class Second {
        private Second() {}

        public static String run() {
            try {
                Thread.sleep(120_000L);
                return "unexpected-timeout";
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return "interrupted";
            }
        }
    }
}
