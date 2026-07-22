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
    static final int MIXIN_API_VERSION = 1;
    static final ExecutionRequirements NONE = new ExecutionRequirements(false, 0);

    private static final String MIXIN_DESCRIPTOR = "Ldev/mcrepl/api/mixin/Mixin;";

    final boolean instrumentation;
    final int mixinApi;

    ExecutionRequirements(boolean instrumentation, int mixinApi) {
        if (mixinApi < 0) throw new IllegalArgumentException("Mixin API requirement cannot be negative");
        this.instrumentation = instrumentation || mixinApi > 0;
        this.mixinApi = mixinApi;
    }

    static ExecutionRequirements fromClasses(Map<String, byte[]> classes) {
        boolean mixins = false;
        for (byte[] bytes : classes.values()) {
            if (hasMixinAnnotation(bytes)) {
                mixins = true;
                break;
            }
        }
        return mixins ? new ExecutionRequirements(true, MIXIN_API_VERSION) : NONE;
    }

    static ExecutionRequirements decode(Object value) {
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException("variant requirements are absent or invalid");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) value;
        for (String key : map.keySet()) {
            if (!"instrumentation".equals(key) && !"mixinApi".equals(key)) {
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
        ExecutionRequirements result = new ExecutionRequirements(
            ((Boolean) rawInstrumentation).booleanValue(), (int) mixin);
        if (result.instrumentation != ((Boolean) rawInstrumentation).booleanValue()) {
            throw new IllegalArgumentException("Mixin API requires instrumentation=true");
        }
        return result;
    }

    Map<String, Object> manifest() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("instrumentation", Boolean.valueOf(instrumentation));
        result.put("mixinApi", Integer.valueOf(mixinApi));
        return result;
    }

    ExecutionRequirements merge(ExecutionRequirements other) {
        if (other == null) return this;
        return new ExecutionRequirements(
            instrumentation || other.instrumentation,
            Math.max(mixinApi, other.mixinApi));
    }

    boolean isEmpty() {
        return !instrumentation && mixinApi == 0;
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
        return missing;
    }

    private static boolean hasMixinAnnotation(byte[] bytes) {
        final boolean[] found = new boolean[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (MIXIN_DESCRIPTOR.equals(descriptor)) found[0] = true;
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found[0];
    }
}
