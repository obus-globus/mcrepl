package dev.mcrepl.api.mixin;

import java.util.Map;

/** Concise entrypoint for installing and removing persistent REPL-owned post-load hooks. */
public final class Mixins {
    private Mixins() {}

    public static Object toggle(Map<String, Object> context, Class<?>... definitions) throws Exception {
        return service(context).toggle(definitions);
    }

    public static Object remove(Map<String, Object> context, Class<?>... definitions) throws Exception {
        return service(context).remove(definitions);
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
