package dev.mcrepl.universal.mixin;

import dev.mcrepl.universal.ModHookBridge;
import java.util.function.BooleanSupplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Optional mapped-server hook. Missing targets are deliberately a clean no-op. */
@Pseudo
@Mixin(targets = {
    "net.minecraft.server.MinecraftServer",
    "net.minecraft.class_3176"
}, remap = false)
abstract class MinecraftServerMixin {
    @Inject(
        method = "tickServer(Ljava/util/function/BooleanSupplier;)V",
        at = @At("HEAD"),
        require = 0,
        remap = false)
    private void mcrepl$drainServer(BooleanSupplier hasTime, CallbackInfo callback) {
        ModHookBridge.drainServer();
    }

    @Inject(
        method = "method_3813(Ljava/util/function/BooleanSupplier;)V",
        at = @At("HEAD"),
        require = 0,
        remap = false)
    private void mcrepl$drainFabricServer(BooleanSupplier hasTime, CallbackInfo callback) {
        ModHookBridge.drainServer();
    }

    @Inject(method = "method_3044()V", at = @At("HEAD"), require = 0, remap = false)
    private void mcrepl$drainLegacyFabricServer(CallbackInfo callback) {
        ModHookBridge.drainServer();
    }

    @Inject(
        method = "method_20324(Ljava/util/function/BooleanSupplier;)V",
        at = @At("HEAD"),
        require = 0,
        remap = false)
    private void mcrepl$drainLegacyFabric113Server(
        BooleanSupplier hasTime,
        CallbackInfo callback) {
        ModHookBridge.drainServer();
    }

    @Inject(
        method = "m_5703_(Ljava/util/function/BooleanSupplier;)V",
        at = @At("HEAD"),
        require = 0,
        remap = false)
    private void mcrepl$drainForgeOfficialServer(BooleanSupplier hasTime, CallbackInfo callback) {
        ModHookBridge.drainServer();
    }

    @Inject(
        method = "func_71217_p(Ljava/util/function/BooleanSupplier;)V",
        at = @At("HEAD"),
        require = 0,
        remap = false)
    private void mcrepl$drainSrgServer(BooleanSupplier hasTime, CallbackInfo callback) {
        ModHookBridge.drainServer();
    }

    @Inject(method = "func_71217_p()V", at = @At("HEAD"), require = 0, remap = false)
    private void mcrepl$drainLegacySrgServer(CallbackInfo callback) {
        ModHookBridge.drainServer();
    }
}
