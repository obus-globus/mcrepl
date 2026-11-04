package fixture;

import java.util.Map;

/** Proves that server-main execution runs on Minecraft's cross-version server thread. */
public final class ServerThreadSnippet {
    private ServerThreadSnippet() {}

    public static Object run(Map<String, Object> context) throws Exception {
        String expected = "Server thread";
        String current = Thread.currentThread().getName();
        return "server-main;current=" + current + ";expected=" + expected
            + ";same=" + expected.equals(current) + ";mode=" + context.get("executionMode");
    }
}
