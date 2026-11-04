package fixture;

import java.util.Map;

/** Cross-version client-lane proof with no Minecraft symbol dependency. */
public final class RawClientThreadSnippet {
    private RawClientThreadSnippet() {}

    public static Object run(Map<String, Object> context) {
        return "client-main;current=" + Thread.currentThread().getName()
            + ";mode=" + context.get("executionMode");
    }
}
