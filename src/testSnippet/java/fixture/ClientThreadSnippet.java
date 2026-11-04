package fixture;

import java.lang.reflect.Method;
import java.util.Map;

/** Proves that client-main execution runs on Minecraft's own client thread. */
public final class ClientThreadSnippet {
    private ClientThreadSnippet() {}

    public static Object run(Map<String, Object> context) throws Exception {
        Class<?> minecraft = Class.forName("net.minecraft.client.Minecraft");
        Object instance = invokeFirst(minecraft, null, "getInstance", "func_71410_x");
        boolean same = Boolean.TRUE.equals(invokeFirst(
            minecraft,
            instance,
            "isSameThread",
            "isCallingFromMinecraftThread",
            "func_152345_ab"));
        return "client-main;current=" + Thread.currentThread().getName() + ";same=" + same
            + ";mode=" + context.get("executionMode");
    }

    private static Object invokeFirst(Class<?> type, Object receiver, String... names) throws Exception {
        NoSuchMethodException missing = null;
        for (String name : names) {
            try {
                Method method = type.getMethod(name);
                return method.invoke(receiver);
            } catch (NoSuchMethodException candidateMissing) {
                missing = candidateMissing;
            }
        }
        throw missing == null ? new NoSuchMethodException(type.getName()) : missing;
    }
}
