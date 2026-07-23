import com.mojang.blaze3d.vertex.VertexSorting;
import dev.mcrepl.api.ReplTarget;
import dev.mcrepl.api.mixin.At;
import dev.mcrepl.api.mixin.Mixin;
import dev.mcrepl.api.mixin.Mixins;
import dev.mcrepl.api.mixin.ModifyReturn;
import dev.mcrepl.api.mixin.Redirect;
import java.lang.reflect.Field;
import java.util.Map;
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
        if (!"client-main".equals(context.get("executionMode"))) {
            throw new IllegalArgumentException(
                "PerfRepl requires --mode=client-main because activation rebuilds renderer state");
        }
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
        SectionRenderDispatcher previous = renderer.getSectionRenderDispatcher();
        if (previous == null) {
            throw new IllegalStateException("active LevelRenderer has no section dispatcher");
        }
        Field dispatcherField = findDispatcherField(renderer, previous);
        previous.blockUntilClear();
        try {
            dispatcherField.set(renderer, null);
            renderer.allChanged();
            SectionRenderDispatcher replacement = renderer.getSectionRenderDispatcher();
            boolean profiled = replacement instanceof ProfiledSectionRenderDispatcher;
            if (profiled != expectProfiled) {
                throw new IllegalStateException(
                    expectProfiled
                        ? "renderer migration did not construct the payload dispatcher"
                        : "renderer restoration retained the payload dispatcher");
            }
            previous.dispose();
            return profiled
                ? ((ProfiledSectionRenderDispatcher) replacement).mcreplSnapshot()
                : "restored Vanilla SectionRenderDispatcher";
        } catch (Throwable failure) {
            restorePreviousDispatcher(renderer, dispatcherField, previous, failure);
            if (failure instanceof RuntimeException) throw (RuntimeException) failure;
            if (failure instanceof Error) throw (Error) failure;
            throw new IllegalStateException("renderer dispatcher migration failed", failure);
        }
    }

    private static Field findDispatcherField(
        LevelRenderer renderer,
        SectionRenderDispatcher expected) {
        Field selected = null;
        try {
            for (Field candidate : LevelRenderer.class.getDeclaredFields()) {
                if (candidate.getType() != SectionRenderDispatcher.class) continue;
                candidate.setAccessible(true);
                if (candidate.get(renderer) != expected) continue;
                if (selected != null) {
                    throw new IllegalStateException(
                        "multiple LevelRenderer dispatcher fields contain the active instance");
                }
                selected = candidate;
            }
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("cannot inspect LevelRenderer dispatcher field", failure);
        }
        if (selected == null) {
            throw new IllegalStateException(
                "cannot locate active SectionRenderDispatcher field structurally");
        }
        return selected;
    }

    private static void restorePreviousDispatcher(
        LevelRenderer renderer,
        Field dispatcherField,
        SectionRenderDispatcher previous,
        Throwable originalFailure) {
        try {
            SectionRenderDispatcher partial =
                (SectionRenderDispatcher) dispatcherField.get(renderer);
            if (partial != null && partial != previous) partial.dispose();
            dispatcherField.set(renderer, previous);
            renderer.allChanged();
        } catch (Throwable recoveryFailure) {
            originalFailure.addSuppressed(recoveryFailure);
        }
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
