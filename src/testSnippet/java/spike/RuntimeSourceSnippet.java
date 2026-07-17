package spike;

import java.util.Map;

/** Source compiled by the promoted CLI to exercise sibling and nested submission classes. */
public final class RuntimeSourceSnippet {
    private RuntimeSourceSnippet() {}

    public static Object run(Map<String, Object> context) {
        return RuntimeSourceHelper.prefix() + Nested.suffix()
            + ";mode=" + context.get("executionMode");
    }

    private static final class Nested {
        static String suffix() {
            return "nested";
        }
    }
}

final class RuntimeSourceHelper {
    private RuntimeSourceHelper() {}

    static String prefix() {
        return "runtime-source+sibling+";
    }
}
