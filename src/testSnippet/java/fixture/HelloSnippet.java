package fixture;

import java.util.Map;

/** Mapping-free submission used by the local execution test. */
public final class HelloSnippet {
    private HelloSnippet() {}

    public static Object run(Map<String, Object> context) {
        Object instrumentation = context.get("instrumentation");
        return "hello-from-submitted-bytecode;instrumentation=" + (instrumentation != null)
            + ";modes=" + context.get("activationModes");
    }
}

