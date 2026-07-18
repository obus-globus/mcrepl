package dev.mcrepl.universal.mixin;

import dev.mcrepl.universal.ModHookBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Optional mapped-client hook. Missing targets are deliberately a clean no-op. */
@Pseudo
@Mixin(targets = {
    "net.minecraft.client.Minecraft",
    "net.minecraft.client.MinecraftClient",
    "net.minecraft.class_310",
    "net.minecraft.class_1600"
}, remap = false)
abstract class MinecraftClientMixin {
    @Inject(method = "tick()V", at = @At("HEAD"), require = 0, remap = false)
    private void mcrepl$drainClient(CallbackInfo callback) {
        ModHookBridge.drainClient();
    }

    @Inject(method = "method_1574()V", at = @At("HEAD"), require = 0, remap = false)
    private void mcrepl$drainFabricClient(CallbackInfo callback) {
        ModHookBridge.drainClient();
    }

    @Inject(method = "method_2954()V", at = @At("HEAD"), require = 0, remap = false)
    private void mcrepl$drainLegacyFabricClient(CallbackInfo callback) {
        ModHookBridge.drainClient();
    }

    @Inject(method = "m_91398_()V", at = @At("HEAD"), require = 0, remap = false)
    private void mcrepl$drainForgeOfficialClient(CallbackInfo callback) {
        ModHookBridge.drainClient();
    }

    @Inject(method = "func_71407_l()V", at = @At("HEAD"), require = 0, remap = false)
    private void mcrepl$drainSrgClient(CallbackInfo callback) {
        ModHookBridge.drainClient();
    }
}
