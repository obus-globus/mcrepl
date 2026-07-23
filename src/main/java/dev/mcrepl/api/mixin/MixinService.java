package dev.mcrepl.api.mixin;

/** Runtime service implemented by the process-wide mcREPL core. */
public interface MixinService {
    Object install(Class<?>... definitions) throws Exception;
}
