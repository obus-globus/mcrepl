package perfrepl;

import com.mojang.blaze3d.vertex.PoseStack;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.LongAdder;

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
    private static final MethodHandle TRUSTED_NORMALS_GETTER;
    private static final MethodHandle TRUSTED_NORMALS_SETTER;
    private static final LongAdder FRESH_ENTRIES = new LongAdder();
    private static final LongAdder REUSED_ENTRIES = new LongAdder();

    static {
        Field trustedNormals = findUniqueField(Pose.class, boolean.class);
        try {
            TRUSTED_NORMALS_GETTER = MethodHandles.lookup().unreflectGetter(trustedNormals);
            TRUSTED_NORMALS_SETTER = MethodHandles.lookup().unreflectSetter(trustedNormals);
        } catch (IllegalAccessException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private final Deque<Pose> active;
    private final Deque<Pose> recycled = new ArrayDeque<Pose>();

    public ReusingPoseStack() {
        this.active = readActiveStack(this);
    }

    @Override
    public void pushPose() {
        Pose previous = active.getLast();
        Pose next = recycled.pollLast();
        if (next == null) {
            next = previous.copy();
            FRESH_ENTRIES.increment();
        } else {
            next.pose().set(previous.pose());
            next.normal().set(previous.normal());
            copyTrustedNormals(previous, next);
            REUSED_ENTRIES.increment();
        }
        active.addLast(next);
    }

    @Override
    public void popPose() {
        recycled.addLast(active.removeLast());
    }

    static long freshEntries() {
        return FRESH_ENTRIES.sum();
    }

    static long reusedEntries() {
        return REUSED_ENTRIES.sum();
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

    private static void copyTrustedNormals(Pose source, Pose target) {
        try {
            boolean trusted = (boolean) TRUSTED_NORMALS_GETTER.invokeExact(source);
            TRUSTED_NORMALS_SETTER.invokeExact(target, trusted);
        } catch (Throwable failure) {
            if (failure instanceof RuntimeException) throw (RuntimeException) failure;
            if (failure instanceof Error) throw (Error) failure;
            throw new IllegalStateException("cannot copy Pose trusted-normal state", failure);
        }
    }
}
