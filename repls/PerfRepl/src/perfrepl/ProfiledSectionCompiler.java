package perfrepl;

import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.core.SectionPos;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;

/**
 * Measures Vanilla section compilation through an ordinary virtual call.
 *
 * The compiler is installed once while its owning dispatcher is constructed;
 * no reflection, Mixin callback, or side-state lookup occurs on this hot path.
 */
final class ProfiledSectionCompiler extends SectionCompiler {
    private final ProfiledSectionRenderDispatcher owner;

    ProfiledSectionCompiler(
        BlockRenderDispatcher blockRenderer,
        BlockEntityRenderDispatcher blockEntityRenderer,
        ProfiledSectionRenderDispatcher owner) {
        super(blockRenderer, blockEntityRenderer);
        this.owner = owner;
    }

    @Override
    public Results compile(
        SectionPos section,
        RenderChunkRegion region,
        VertexSorting sorting,
        SectionBufferBuilderPack buffers) {
        long started = System.nanoTime();
        boolean success = false;
        try {
            Results result = super.compile(section, region, sorting, buffers);
            success = true;
            return result;
        } finally {
            ReusingPoseStack.finishSection();
            owner.recordCompile(System.nanoTime() - started, success);
        }
    }
}
