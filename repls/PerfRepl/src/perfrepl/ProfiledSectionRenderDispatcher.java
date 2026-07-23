package perfrepl;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.TracingExecutor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

/**
 * Payload-owned renderer state with no reflective hot-path access or side map.
 *
 * The first prototype measures the synchronous compile and upload-drain seams
 * while delegating their behavior to Vanilla. Later implementations can replace
 * one measured stage at a time without changing the factory/lifecycle design.
 */
public final class ProfiledSectionRenderDispatcher extends SectionRenderDispatcher {
    private final long createdAtNanos = System.nanoTime();
    private final String backendMarker = readBackendMarker();
    private final LongAdder scheduledTasks = new LongAdder();
    private final LongAdder compileCalls = new LongAdder();
    private final LongAdder compileFailures = new LongAdder();
    private final LongAdder compileNanos = new LongAdder();
    private final LongAdder synchronousRebuilds = new LongAdder();
    private final LongAdder synchronousRebuildNanos = new LongAdder();
    private final LongAdder uploadDrains = new LongAdder();
    private final LongAdder uploadDrainNanos = new LongAdder();
    private boolean disposed;

    public ProfiledSectionRenderDispatcher(
        ClientLevel level,
        LevelRenderer renderer,
        TracingExecutor executor,
        RenderBuffers renderBuffers,
        BlockRenderDispatcher blockRenderer,
        BlockEntityRenderDispatcher blockEntityRenderer) {
        super(
            level,
            renderer,
            executor,
            renderBuffers,
            blockRenderer,
            blockEntityRenderer);
        installProfiledCompiler(blockRenderer, blockEntityRenderer);
    }

    @Override
    public void schedule(RenderSection.CompileTask task) {
        scheduledTasks.increment();
        super.schedule(task);
    }

    @Override
    public void rebuildSectionSync(RenderSection section, RenderRegionCache regionCache) {
        long started = System.nanoTime();
        try {
            super.rebuildSectionSync(section, regionCache);
        } finally {
            synchronousRebuilds.increment();
            synchronousRebuildNanos.add(System.nanoTime() - started);
        }
    }

    @Override
    public void uploadAllPendingUploads() {
        long started = System.nanoTime();
        try {
            super.uploadAllPendingUploads();
        } finally {
            uploadDrains.increment();
            uploadDrainNanos.add(System.nanoTime() - started);
        }
    }

    @Override
    public String getStats() {
        return super.getStats() + " | " + mcreplSnapshot();
    }

    @Override
    public void dispose() {
        disposed = true;
        super.dispose();
    }

    void recordCompile(long nanos, boolean success) {
        compileCalls.increment();
        compileNanos.add(nanos);
        if (!success) compileFailures.increment();
    }

    public String mcreplSnapshot() {
        return "mcREPL[" + backendMarker
            + " ageMs=" + ((System.nanoTime() - createdAtNanos) / 1_000_000L)
            + " scheduled=" + scheduledTasks.sum()
            + " compiles=" + compileCalls.sum()
            + " compileFailures=" + compileFailures.sum()
            + " compileMs=" + nanosToMillis(compileNanos.sum())
            + " poseFresh=" + ReusingPoseStack.freshEntries()
            + " poseReused=" + ReusingPoseStack.reusedEntries()
            + " poseVerified=" + ReusingPoseStack.verified()
            + " syncRebuilds=" + synchronousRebuilds.sum()
            + " syncRebuildMs=" + nanosToMillis(synchronousRebuildNanos.sum())
            + " uploadDrains=" + uploadDrains.sum()
            + " uploadMs=" + nanosToMillis(uploadDrainNanos.sum())
            + " disposed=" + disposed + ']';
    }

    private void installProfiledCompiler(
        BlockRenderDispatcher blockRenderer,
        BlockEntityRenderDispatcher blockEntityRenderer) {
        Field selected = null;
        for (Field candidate : SectionRenderDispatcher.class.getDeclaredFields()) {
            if (candidate.getType() != SectionCompiler.class) continue;
            if (selected != null) {
                throw new IllegalStateException(
                    "multiple SectionCompiler fields found in SectionRenderDispatcher");
            }
            selected = candidate;
        }
        if (selected == null) {
            throw new IllegalStateException(
                "cannot locate SectionRenderDispatcher compiler field structurally");
        }

        ProfiledSectionCompiler replacement =
            new ProfiledSectionCompiler(blockRenderer, blockEntityRenderer, this);
        try {
            selected.setAccessible(true);
            if (selected.get(this) == null) {
                throw new IllegalStateException(
                    "SectionRenderDispatcher compiler was not initialized");
            }
            selected.set(this, replacement);
            if (selected.get(this) != replacement) {
                throw new IllegalStateException(
                    "SectionRenderDispatcher compiler replacement was not retained");
            }
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException(
                "cannot replace SectionRenderDispatcher compiler", failure);
        }
    }

    private static String nanosToMillis(long nanos) {
        long whole = nanos / 1_000_000L;
        long fraction = (nanos / 1_000L) % 1_000L;
        return whole + "." + pad3(fraction);
    }

    private static String pad3(long value) {
        if (value < 10L) return "00" + value;
        if (value < 100L) return "0" + value;
        return Long.toString(value);
    }

    private static String readBackendMarker() {
        String path = "perfrepl/backend.txt";
        InputStream input =
            ProfiledSectionRenderDispatcher.class.getClassLoader().getResourceAsStream(path);
        if (input == null) throw new IllegalStateException("missing payload resource " + path);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[256];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            String marker = new String(output.toByteArray(), StandardCharsets.UTF_8).trim();
            if (marker.isEmpty()) throw new IllegalStateException("empty payload resource " + path);
            return marker;
        } catch (IOException failure) {
            throw new IllegalStateException("cannot read payload resource " + path, failure);
        } finally {
            try {
                input.close();
            } catch (IOException ignored) {
                // The complete resource was already consumed.
            }
        }
    }
}
