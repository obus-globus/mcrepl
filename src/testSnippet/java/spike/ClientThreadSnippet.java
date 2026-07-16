package spike;

import java.lang.reflect.Method;
import java.util.Map;

/** Proves that client-main execution runs on Minecraft's own client thread. */
public final class ClientThreadSnippet {
    private ClientThreadSnippet() {}

    public static Object run(Map<String, Object> context) throws Exception {
        Class<?> minecraft = Class.forName("net.minecraft.client.Minecraft");
        Object instance = minecraft.getMethod("getInstance").invoke(null);
        Method isSameThread = minecraft.getMethod("isSameThread");
        boolean same = Boolean.TRUE.equals(isSameThread.invoke(instance));
        return "client-main;current=" + Thread.currentThread().getName() + ";same=" + same
            + ";mode=" + context.get("executionMode");
    }
}
