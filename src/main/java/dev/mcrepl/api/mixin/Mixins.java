package dev.mcrepl.api.mixin;

import java.util.Map;

/** Concise entrypoint for installing persistent REPL-owned post-load hooks. */
public final class Mixins {
    private Mixins() {}

    public static Object install(Map<String, Object> context, Class<?>... definitions) throws Exception {
        return service(context).install(definitions);
    }

    /**
     * Publishes definitions transactionally, then runs activation on the stored execution thread.
     * An activation failure rolls the just-published definitions back.
     */
    public static Object install(
        Map<String, Object> context,
        Runnable afterInstall,
        Class<?>... definitions) throws Exception {
        if (afterInstall == null) {
            throw new IllegalArgumentException("after-install callback is null");
        }
        return service(context).installAfter(afterInstall, definitions);
    }

    private static MixinService service(Map<String, Object> context) {
        if (context == null) throw new IllegalArgumentException("mcREPL context is null");
        Object service = context.get("mixins");
        if (!(service instanceof MixinService)) {
            throw new IllegalStateException("target mcREPL does not provide the Mixin-style hook service");
        }
        return (MixinService) service;
    }
}
