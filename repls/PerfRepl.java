import dev.mcrepl.api.ReplTarget;
import dev.mcrepl.api.mixin.At;
import dev.mcrepl.api.mixin.Mixin;
import dev.mcrepl.api.mixin.Mixins;
import dev.mcrepl.api.mixin.ModifyReturn;
import dev.mcrepl.api.mixin.Redirect;
import java.util.Map;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.TracingExecutor;
import net.minecraft.core.SectionPos;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import perfrepl.ProfiledSectionRenderDispatcher;

/**
 * First payload-owned chunk-renderer prototype.
 *
 * This deliberately preserves Vanilla rendering behavior. It proves the
 * constructor/factory migration, ordinary stateful sidecar classes, packaged
 * resources, hot virtual overrides, measurements, and clean restoration needed
 * before replacing individual chunk compilation stages with faster algorithms.
 */
@ReplTarget(
    versions = "1.21.3",
    loaders = "*",
    sides = "client",
    defaultMapping = "mojmap")
public final class PerfRepl {
    private PerfRepl() {}

    public static Object run(final Map<String, Object> context) throws Exception {
        return Mixins.install(context, new Runnable() {
            @Override
            public void run() {
                recreateDispatcher(true);
            }
        }, DispatcherFactoryMixin.class, SectionCompileProfileMixin.class);
    }

    /**
     * mcREPL restores DispatcherFactoryMixin before invoking this method, so
     * rebuilding here constructs Vanilla's dispatcher again.
     */
    public static Object uninstall(Map<String, Object> context) {
        return recreateDispatcher(false);
    }

    private static String recreateDispatcher(boolean expectProfiled) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) {
            return expectProfiled
                ? "installed; no active level needs migration"
                : "uninstalled; no active level needs restoration";
        }

        LevelRenderer renderer = minecraft.levelRenderer;
        renderer.setLevel(null);
        renderer.setLevel(level);
        SectionRenderDispatcher dispatcher = renderer.getSectionRenderDispatcher();
        boolean profiled = dispatcher instanceof ProfiledSectionRenderDispatcher;
        if (profiled != expectProfiled) {
            throw new IllegalStateException(
                expectProfiled
                    ? "renderer migration did not construct the payload dispatcher"
                    : "renderer restoration retained the payload dispatcher");
        }
        return profiled
            ? ((ProfiledSectionRenderDispatcher) dispatcher).mcreplSnapshot()
            : "restored Vanilla SectionRenderDispatcher";
    }

    @Mixin(LevelRenderer.class)
    static final class DispatcherFactoryMixin {
        private DispatcherFactoryMixin() {}

        @Redirect(
            method = "allChanged",
            descriptor = "()V",
            at = @At(
                value = "NEW",
                owner = SectionRenderDispatcher.class,
                ordinal = 0))
        static SectionRenderDispatcher createDispatcher(
            ClientLevel level,
            LevelRenderer renderer,
            TracingExecutor executor,
            RenderBuffers renderBuffers,
            BlockRenderDispatcher blockRenderer,
            BlockEntityRenderDispatcher blockEntityRenderer) {
            return new ProfiledSectionRenderDispatcher(
                level,
                renderer,
                executor,
                renderBuffers,
                blockRenderer,
                blockEntityRenderer);
        }
    }

    /**
     * Counts the real asynchronous compile completions. This is deliberately a
     * return observer rather than a replacement: the baseline must preserve
     * Vanilla's compiler exactly before a later payload substitutes one stage.
     */
    @Mixin(SectionCompiler.class)
    static final class SectionCompileProfileMixin {
        private SectionCompileProfileMixin() {}

        @ModifyReturn(method = "compile")
        static SectionCompiler.Results afterCompile(
            SectionCompiler.Results result,
            SectionCompiler compiler,
            SectionPos section,
            RenderChunkRegion region,
            VertexSorting sorting,
            SectionBufferBuilderPack buffers) {
            ProfiledSectionRenderDispatcher.recordCompletedCompile();
            return result;
        }
    }
}
