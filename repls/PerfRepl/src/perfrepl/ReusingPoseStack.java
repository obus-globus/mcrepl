package perfrepl;

import com.mojang.blaze3d.vertex.PoseStack;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Deque;
import java.util.concurrent.atomic.LongAdder;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * A section-local pose stack that recycles entries after {@link #popPose()}.
 *
 * <p>The allocation-reduction strategy is independently adapted for mcREPL
 * after studying Embeddium's reusable pose-stack optimization. Unlike a normal
 * Mixin field addition, this payload-owned subclass is schema-neutral and
 * disappears with the section compile that owns it.
 *
 * @see <a href="https://github.com/FiniteReality/embeddium/blob/dee0ebde6aea8b158613cd3b8ea5cdf0c1f6a9bf/src/main/java/me/jellysquid/mods/sodium/mixin/core/render/MatrixStackMixin.java">Embeddium's reusable stack</a>
 */
public final class ReusingPoseStack extends PoseStack {
    private static final Field ACTIVE_STACK_FIELD = findUniqueField(PoseStack.class, Deque.class);
    private static final LongAdder FRESH_ENTRIES = new LongAdder();
    private static final LongAdder REUSED_ENTRIES = new LongAdder();
    private static final ThreadLocal<ReusingPoseStack> CURRENT =
        new ThreadLocal<ReusingPoseStack>();
    private static volatile boolean verified;

    private final Deque<Pose> active;
    private boolean[] recyclable = new boolean[8];
    private Pose[] cached = new Pose[8];
    private int depth = 1;
    private long freshEntries;
    private long reusedEntries;

    public ReusingPoseStack() {
        this.active = readActiveStack(this);
        recyclable[0] = true;
        CURRENT.set(this);
    }

    @Override
    public void pushPose() {
        Pose previous = active.getLast();
        boolean sourceIsRecyclable = recyclable[depth - 1];
        ensureDepth(depth + 1);
        Pose next = sourceIsRecyclable ? cached[depth] : null;
        if (next == null) {
            next = previous.copy();
            ++freshEntries;
            if (sourceIsRecyclable) cached[depth] = next;
        } else {
            next.pose().set(previous.pose());
            next.normal().set(previous.normal());
            ++reusedEntries;
        }
        active.addLast(next);
        recyclable[depth++] = sourceIsRecyclable;
    }

    @Override
    public void popPose() {
        if (!recyclable[depth - 1]) cached[depth - 1] = null;
        active.removeLast();
        --depth;
    }

    @Override
    public void scale(float x, float y, float z) {
        super.scale(x, y, z);
        if (Math.abs(x) != Math.abs(y) || Math.abs(y) != Math.abs(z)) {
            recyclable[depth - 1] = false;
        }
    }

    @Override
    public void mulPose(Matrix4f matrix) {
        super.mulPose(matrix);
        // Some matrices preserve the trusted-normal fast path, but treating
        // every general matrix as unsafe is conservative and off the section
        // compiler's translate-only hot path.
        recyclable[depth - 1] = false;
    }

    @Override
    public void setIdentity() {
        super.setIdentity();
        recyclable[depth - 1] = true;
    }

    /**
     * Proves observable stack equivalence before any live hook is staged.
     */
    public static synchronized void verifyBehavior() {
        if (verified) return;
        verifyBehaviorSequence();
        verified = true;
        // The resident counters describe real section compilation only.
        FRESH_ENTRIES.reset();
        REUSED_ENTRIES.reset();
        CURRENT.remove();
    }

    static long freshEntries() {
        return FRESH_ENTRIES.sum();
    }

    static long reusedEntries() {
        return REUSED_ENTRIES.sum();
    }

    static boolean verified() {
        return verified;
    }

    static void finishSection() {
        ReusingPoseStack stack = CURRENT.get();
        if (stack == null) return;
        FRESH_ENTRIES.add(stack.freshEntries);
        REUSED_ENTRIES.add(stack.reusedEntries);
        CURRENT.remove();
    }

    private static Field findUniqueField(Class<?> owner, Class<?> type) {
        Field selected = null;
        for (Field candidate : owner.getDeclaredFields()) {
            if (candidate.getType() != type) continue;
            if (selected != null) {
                throw new IllegalStateException(
                    "multiple " + type.getName() + " fields found in " + owner.getName());
            }
            selected = candidate;
        }
        if (selected == null) {
            throw new IllegalStateException(
                "cannot locate " + type.getName() + " field in " + owner.getName());
        }
        selected.setAccessible(true);
        return selected;
    }

    @SuppressWarnings("unchecked")
    private static Deque<Pose> readActiveStack(PoseStack stack) {
        try {
            return (Deque<Pose>) ACTIVE_STACK_FIELD.get(stack);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("cannot access PoseStack storage", failure);
        }
    }

    private void ensureDepth(int required) {
        if (required > recyclable.length) {
            recyclable = Arrays.copyOf(recyclable, recyclable.length * 2);
            cached = Arrays.copyOf(cached, cached.length * 2);
        }
    }

    private static void verifyBehaviorSequence() {
        PoseStack vanilla = new PoseStack();
        ReusingPoseStack reusing = new ReusingPoseStack();
        assertEquivalent("root", vanilla, reusing);

        vanilla.pushPose();
        reusing.pushPose();
        vanilla.translate(0.25f, -0.5f, 0.75f);
        reusing.translate(0.25f, -0.5f, 0.75f);
        vanilla.scale(2.0f, 3.0f, 4.0f);
        reusing.scale(2.0f, 3.0f, 4.0f);
        Quaternionf rotation = new Quaternionf().rotateXYZ(0.2f, -0.4f, 0.1f);
        vanilla.mulPose(rotation);
        reusing.mulPose(rotation);
        assertEquivalent("nested non-uniform transform", vanilla, reusing);

        vanilla.pushPose();
        reusing.pushPose();
        vanilla.rotateAround(rotation, 0.5f, 0.25f, -0.75f);
        reusing.rotateAround(rotation, 0.5f, 0.25f, -0.75f);
        vanilla.mulPose(new Matrix4f().translation(0.125f, 0.25f, 0.5f));
        reusing.mulPose(new Matrix4f().translation(0.125f, 0.25f, 0.5f));
        assertEquivalent("second nesting level", vanilla, reusing);

        vanilla.popPose();
        reusing.popPose();
        assertEquivalent("nested pop", vanilla, reusing);
        vanilla.popPose();
        reusing.popPose();
        assertEquivalent("root restore", vanilla, reusing);

        // The earlier non-uniform scale made its cached entry unsafe. Reusing
        // this depth again proves that the stale hidden normal state was
        // discarded rather than copied into a later translation-only pose.
        vanilla.pushPose();
        reusing.pushPose();
        vanilla.translate(-0.75f, 0.5f, 0.25f);
        reusing.translate(-0.75f, 0.5f, 0.25f);
        assertEquivalent("recycled trusted-normal state", vanilla, reusing);
        vanilla.popPose();
        reusing.popPose();
        assertEquivalent("final root", vanilla, reusing);
    }

    private static void assertEquivalent(
        String stage,
        PoseStack expected,
        PoseStack actual) {
        if (expected.clear() != actual.clear()) {
            throw new IllegalStateException(stage + ": stack depth differs");
        }
        assertFloats(stage + " pose", matrixValues(expected.last().pose()),
            matrixValues(actual.last().pose()));
        assertFloats(stage + " normal", matrixValues(expected.last().normal()),
            matrixValues(actual.last().normal()));

        Vector3f expectedNormal = new Vector3f();
        Vector3f actualNormal = new Vector3f();
        expected.last().transformNormal(0.31f, -0.47f, 0.83f, expectedNormal);
        actual.last().transformNormal(0.31f, -0.47f, 0.83f, actualNormal);
        assertFloats(stage + " transformed normal",
            new float[]{expectedNormal.x, expectedNormal.y, expectedNormal.z},
            new float[]{actualNormal.x, actualNormal.y, actualNormal.z});
    }

    private static float[] matrixValues(Matrix4f matrix) {
        return matrix.get(new float[16]);
    }

    private static float[] matrixValues(Matrix3f matrix) {
        return matrix.get(new float[9]);
    }

    private static void assertFloats(String stage, float[] expected, float[] actual) {
        for (int index = 0; index < expected.length; ++index) {
            if (Math.abs(expected[index] - actual[index]) > 1.0E-6f) {
                throw new IllegalStateException(
                    stage + " differs at " + index + ": "
                        + expected[index] + " != " + actual[index]);
            }
        }
    }

}
