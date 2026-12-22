import dev.mcrepl.api.ReplMode;
import dev.mcrepl.api.ReplTarget;
import dev.mcrepl.api.SourceMapping;
import dev.mcrepl.api.Ver;
import dev.mcrepl.api.mixin.At;
import dev.mcrepl.api.mixin.Mixin;
import dev.mcrepl.api.mixin.Mixins;
import dev.mcrepl.api.mixin.ModifyReturn;
import dev.mcrepl.api.mixin.Redirect;
import java.util.Arrays;
import java.util.Map;

/**
 * Installs client-side fullbright without changing the user's saved gamma setting.
 *
 * <p>The CPU-lightmap implementations replace Minecraft's final lightmap pixels immediately before
 * upload. That is deliberately later than lighting-calculation transformers such as the original
 * 1.7.10 HardcoreDarkness mod.
 */
@ReplTarget(
    versions = "[1.7.10,26.4.1]",
    loaders = "*",
    sides = "client",
    defaultMapping = "feather")
@SourceMapping(value = "mojmap", versions = "[1.14.4,26.4.1]")
@ReplMode("client-main")
public final class Fullbright {
    private Fullbright() {}

    public static Object run(Map<String, Object> context) throws Exception {
        return Mixins.install(context, LightmapHook.class);
    }

    @Ver(versions = "[1.7.10,1.12.2]")
    @Mixin(net.minecraft.client.render.GameRenderer.class)
    static final class LightmapHook$classicalPixels {
        @Redirect(
            method = "updateLightMap",
            descriptor = "(F)V",
            at = @At(
                value = "INVOKE",
                owner = net.minecraft.client.render.texture.DynamicTexture.class,
                name = "upload",
                ordinal = 0))
        static void uploadWhite(
            net.minecraft.client.render.texture.DynamicTexture texture) {
            Arrays.fill(texture.getPixels(), -1);
            texture.upload();
        }
    }

    @Ver(versions = "[1.13,1.13.2]")
    @Mixin(net.minecraft.client.render.LightMap.class)
    static final class LightmapHook$nativePixelsMinecraftPackage {
        @Redirect(
            method = "update",
            descriptor = "(F)V",
            at = @At(
                value = "INVOKE",
                owner = net.minecraft.client.render.texture.DynamicTexture.class,
                name = "upload",
                ordinal = 0))
        static void uploadWhite(
            net.minecraft.client.render.texture.DynamicTexture texture) {
            net.minecraft.client.render.platform.NativeImage pixels = texture.getPixels();
            for (int y = 0; y < pixels.getHeight(); y++) {
                for (int x = 0; x < pixels.getWidth(); x++) {
                    pixels.setPixelRGBA(x, y, -1);
                }
            }
            texture.upload();
        }
    }

    @Ver(versions = "[1.14,1.14.3]")
    @Mixin(net.minecraft.client.render.LightMap.class)
    static final class LightmapHook$nativePixelsBlaze3dPackage {
        @Redirect(
            method = "update",
            descriptor = "(F)V",
            at = @At(
                value = "INVOKE",
                owner = net.minecraft.client.render.texture.DynamicTexture.class,
                name = "upload",
                ordinal = 0))
        static void uploadWhite(
            net.minecraft.client.render.texture.DynamicTexture texture) {
            com.mojang.blaze3d.platform.NativeImage pixels = texture.getPixels();
            for (int y = 0; y < pixels.getHeight(); y++) {
                for (int x = 0; x < pixels.getWidth(); x++) {
                    pixels.setPixelRGBA(x, y, -1);
                }
            }
            texture.upload();
        }
    }

    @Ver(versions = "[1.14.4,1.21.1]")
    @Mixin(net.minecraft.client.renderer.LightTexture.class)
    static final class LightmapHook$nativePixelsMojmap {
        @Redirect(
            method = "updateLightTexture",
            descriptor = "(F)V",
            at = @At(
                value = "INVOKE",
                owner = net.minecraft.client.renderer.texture.DynamicTexture.class,
                name = "upload",
                ordinal = 0))
        static void uploadWhite(
            net.minecraft.client.renderer.texture.DynamicTexture texture) {
            com.mojang.blaze3d.platform.NativeImage pixels = texture.getPixels();
            for (int y = 0; y < pixels.getHeight(); y++) {
                for (int x = 0; x < pixels.getWidth(); x++) {
                    pixels.setPixelRGBA(x, y, -1);
                }
            }
            texture.upload();
        }
    }

    /**
     * Minecraft 1.21.2 moved lightmap generation to a GPU shader. Override only the gamma option
     * value seen by callers, selected by identity, while leaving every other option untouched.
     */
    @Ver(versions = "[1.21.2,26.4.1]")
    @Mixin(net.minecraft.client.OptionInstance.class)
    static final class LightmapHook$gpuLightmap {
        @ModifyReturn(method = "get")
        static Object overrideGamma(
            Object original,
            net.minecraft.client.OptionInstance self) {
            net.minecraft.client.Minecraft minecraft =
                net.minecraft.client.Minecraft.getInstance();
            if (minecraft != null
                && minecraft.options != null
                && self == minecraft.options.gamma()) {
                return Double.valueOf(1000.0D);
            }
            return original;
        }
    }
}
