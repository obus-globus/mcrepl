package dev.mcrepl.api.mixin;

/** Runtime service implemented by the process-wide mcREPL core. */
public interface MixinService {
    Object toggle(Class<?>... definitions) throws Exception;
    Object remove(Class<?>... definitions) throws Exception;
}
