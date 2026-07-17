package spike;

/** Occupies an async execution worker until service shutdown interrupts it. */
public final class BlockingSnippet {
    private BlockingSnippet() {}

    public static String run() {
        try {
            Thread.sleep(120_000L);
            return "unexpected-timeout";
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return "interrupted-by-service-stop";
        }
    }
}
