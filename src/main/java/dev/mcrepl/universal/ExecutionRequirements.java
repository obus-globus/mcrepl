package dev.mcrepl.universal;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/** Exact execution capabilities inferred by the CLI and enforced again by the target endpoint. */
final class ExecutionRequirements {
    static final int MIXIN_API_VERSION = 4;
    static final int MANAGED_LIFECYCLE_VERSION = 2;
    static final ExecutionRequirements NONE = new ExecutionRequirements(false, 0, 0);

    private static final String MIXIN_DESCRIPTOR = "Ldev/mcrepl/api/mixin/Mixin;";

    final boolean instrumentation;
    final int mixinApi;
    final int managedLifecycle;

    ExecutionRequirements(boolean instrumentation, int mixinApi) {
        this(instrumentation, mixinApi, mixinApi > 0 ? MANAGED_LIFECYCLE_VERSION : 0);
    }

    ExecutionRequirements(boolean instrumentation, int mixinApi, int managedLifecycle) {
        if (mixinApi < 0) throw new IllegalArgumentException("Mixin API requirement cannot be negative");
        if (managedLifecycle < 0) {
            throw new IllegalArgumentException("managed lifecycle requirement cannot be negative");
        }
        if (mixinApi > 0 && managedLifecycle == 0) {
            throw new IllegalArgumentException("Mixin API requires managed lifecycle support");
        }
        this.instrumentation = instrumentation || mixinApi > 0;
        this.mixinApi = mixinApi;
        this.managedLifecycle = managedLifecycle;
    }

    static ExecutionRequirements fromClasses(Map<String, byte[]> classes) {
        boolean mixins = false;
        boolean cleanup = false;
        for (byte[] bytes : classes.values()) {
            ClassRequirements found = inspect(bytes);
            mixins |= found.mixin;
            cleanup |= found.cleanup;
        }
        return mixins || cleanup
            ? new ExecutionRequirements(
                mixins, mixins ? MIXIN_API_VERSION : 0, MANAGED_LIFECYCLE_VERSION)
            : NONE;
    }

    static ExecutionRequirements decode(Object value) {
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException("variant requirements are absent or invalid");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) value;
        for (String key : map.keySet()) {
            if (!"instrumentation".equals(key) && !"mixinApi".equals(key)
                && !"managedLifecycle".equals(key)) {
                throw new IllegalArgumentException("unknown execution requirement " + key);
            }
        }
        Object rawInstrumentation = map.get("instrumentation");
        if (!(rawInstrumentation instanceof Boolean)) {
            throw new IllegalArgumentException("instrumentation requirement is absent or invalid");
        }
        Object rawMixin = map.get("mixinApi");
        if (!(rawMixin instanceof Number)) {
            throw new IllegalArgumentException("Mixin API requirement is absent or invalid");
        }
        long mixin = ((Number) rawMixin).longValue();
        if (mixin < 0 || mixin > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Mixin API requirement is outside integer range");
        }
        Object rawLifecycle = map.get("managedLifecycle");
        if (!(rawLifecycle instanceof Number)) {
            throw new IllegalArgumentException("managed lifecycle requirement is absent or invalid");
        }
        long lifecycle = ((Number) rawLifecycle).longValue();
        if (lifecycle < 0 || lifecycle > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("managed lifecycle requirement is outside integer range");
        }
        ExecutionRequirements result = new ExecutionRequirements(
            ((Boolean) rawInstrumentation).booleanValue(), (int) mixin, (int) lifecycle);
        if (result.instrumentation != ((Boolean) rawInstrumentation).booleanValue()) {
            throw new IllegalArgumentException("Mixin API requires instrumentation=true");
        }
        return result;
    }

    Map<String, Object> manifest() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("instrumentation", Boolean.valueOf(instrumentation));
        result.put("mixinApi", Integer.valueOf(mixinApi));
        result.put("managedLifecycle", Integer.valueOf(managedLifecycle));
        return result;
    }

    ExecutionRequirements merge(ExecutionRequirements other) {
        if (other == null) return this;
        return new ExecutionRequirements(
            instrumentation || other.instrumentation,
            Math.max(mixinApi, other.mixinApi),
            Math.max(managedLifecycle, other.managedLifecycle));
    }

    boolean isEmpty() {
        return !instrumentation && mixinApi == 0 && managedLifecycle == 0;
    }

    List<String> missingFrom(Map<String, Object> targetInfo) {
        List<String> missing = new ArrayList<String>();
        Object raw = targetInfo.get("capabilities");
        if (!(raw instanceof Map)) {
            missing.add("capability advertisement");
            return missing;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> capabilities = (Map<String, Object>) raw;
        if (instrumentation && !Boolean.TRUE.equals(capabilities.get("instrumentation"))) {
            missing.add("instrumentation");
        }
        Object availableMixin = capabilities.get("mixinApi");
        int version = availableMixin instanceof Number ? ((Number) availableMixin).intValue() : 0;
        if (mixinApi > version) missing.add("mixinApi>=" + mixinApi);
        Object availableLifecycle = capabilities.get("managedLifecycle");
        int lifecycleVersion = availableLifecycle instanceof Number
            ? ((Number) availableLifecycle).intValue() : 0;
        if (managedLifecycle > lifecycleVersion) {
            missing.add("managedLifecycle>=" + managedLifecycle);
        }
        return missing;
    }

    private static ClassRequirements inspect(byte[] bytes) {
        final boolean[] mixin = new boolean[1];
        final boolean[] cleanup = new boolean[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (MIXIN_DESCRIPTOR.equals(descriptor)) mixin[0] = true;
                return null;
            }

            @Override
            public org.objectweb.asm.MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                if ("uninstall".equals(name)
                    && descriptor.startsWith("(Ljava/util/Map;)")
                    && (access & Opcodes.ACC_STATIC) != 0) {
                    cleanup[0] = true;
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return new ClassRequirements(mixin[0], cleanup[0]);
    }

    private static final class ClassRequirements {
        final boolean mixin;
        final boolean cleanup;

        ClassRequirements(boolean mixin, boolean cleanup) {
            this.mixin = mixin;
            this.cleanup = cleanup;
        }
    }
}
