package dev.mcrepl.universal;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** Installs one exact-evidence hook transaction and owns its restoration ledger. */
final class HookManager {
    private final List<HookPlan> plans;
    private final String lane;
    private final BaselineLedger ledger = new BaselineLedger();
    private volatile String state = "not-attempted";
    private volatile String detail = "Instrumentation has not been supplied";
    private Instrumentation instrumentation;
    private Class<?> target;
    private ClassFileTransformer transformer;

    HookManager(List<HookPlan> plans, String lane) {
        if (plans == null || plans.isEmpty()) throw new IllegalArgumentException("hook plans are empty");
        this.plans = new ArrayList<HookPlan>(plans);
        this.lane = lane;
    }

    synchronized void refresh(Instrumentation supplied) {
        if (transformer != null || supplied == null) return;
        if (!supplied.isRetransformClassesSupported()) {
            state = "unsupported";
            detail = "VM does not support class retransformation";
            return;
        }

        Map<Class<?>, byte[]> baselines = new IdentityHashMap<Class<?>, byte[]>();
        List<Match> matches = new ArrayList<Match>();
        List<String> loadedNames = new ArrayList<String>();
        try {
            for (HookPlan candidate : plans) {
                Class<?> loaded = findLoaded(supplied, candidate.targetClassName);
                if (loaded == null) continue;
                if (!loadedNames.contains(loaded.getName())) loadedNames.add(loaded.getName());
                if (!supplied.isModifiableClass(loaded)) continue;
                byte[] baseline = baselines.get(loaded);
                if (baseline == null) {
                    baseline = captureBaseline(supplied, loaded);
                    baselines.put(loaded, baseline);
                }
                if (candidate.matches(baseline)) matches.add(new Match(candidate, loaded, baseline));
            }
        } catch (Throwable failure) {
            state = "failed";
            detail = failure.getClass().getName() + ": " + String.valueOf(failure.getMessage());
            return;
        }
        if (loadedNames.isEmpty()) {
            state = "waiting";
            detail = "target class is not loaded: " + targetNames();
            return;
        }
        if (baselines.isEmpty()) {
            state = "unsupported";
            detail = "loaded target class is not modifiable: " + loadedNames;
            return;
        }
        if (matches.isEmpty()) {
            state = "unsupported";
            detail = "no exact hook shape matched; tried " + planIds();
            return;
        }
        if (matches.size() != 1) {
            state = "unsupported";
            detail = "ambiguous exact hook evidence; matched " + matchIds(matches);
            return;
        }

        Match match = matches.get(0);
        HookPlan plan = match.plan;
        Class<?> loadedTarget = match.target;

        try {
            byte[] baseline = match.baseline;
            BootstrapBridge.install(supplied);
            byte[] candidate = plan.prepare(baseline);
            StructuralVerifier.verifyMethodBodyOnly(baseline, candidate);

            FixedTransformer published = new FixedTransformer(loadedTarget, candidate);
            supplied.addTransformer(published, true);
            try {
                supplied.retransformClasses(loadedTarget);
            } catch (Throwable publishFailure) {
                supplied.removeTransformer(published);
                try {
                    supplied.retransformClasses(loadedTarget);
                } catch (Throwable ignored) {}
                throw publishFailure;
            }

            instrumentation = supplied;
            target = loadedTarget;
            transformer = published;
            ledger.installed(plan, loadedTarget, baseline, candidate);
            state = "installed";
            detail = plan.id;
            System.out.println("[mcrepl] installed " + lane + " hook plan=" + plan.id
                + " target=" + loadedTarget.getName());
        } catch (Throwable failure) {
            state = "failed";
            detail = failure.getClass().getName() + ": " + String.valueOf(failure.getMessage());
            System.err.println("[mcrepl] " + lane + " hook unavailable: " + detail);
        }
    }

    private String targetNames() {
        List<String> names = new ArrayList<String>();
        for (HookPlan plan : plans) if (!names.contains(plan.targetClassName)) names.add(plan.targetClassName);
        return names.toString();
    }

    private String planIds() {
        List<String> ids = new ArrayList<String>();
        for (HookPlan plan : plans) ids.add(plan.id);
        return ids.toString();
    }

    private static String matchIds(List<Match> matches) {
        List<String> ids = new ArrayList<String>();
        for (Match match : matches) ids.add(match.plan.id);
        return ids.toString();
    }

    synchronized boolean isAvailable() {
        return transformer != null && "installed".equals(state);
    }

    synchronized void stop() {
        ClassFileTransformer currentTransformer = transformer;
        Instrumentation currentInstrumentation = instrumentation;
        Class<?> currentTarget = target;
        transformer = null;
        instrumentation = null;
        target = null;
        if (currentTransformer != null && currentInstrumentation != null) {
            currentInstrumentation.removeTransformer(currentTransformer);
            if (currentTarget != null && currentInstrumentation.isModifiableClass(currentTarget)) {
                try {
                    currentInstrumentation.retransformClasses(currentTarget);
                    state = "stopped";
                    detail = "hook removed and target retransformed without mcREPL transformer";
                } catch (Throwable failure) {
                    state = "restore-failed";
                    detail = failure.getClass().getName() + ": " + String.valueOf(failure.getMessage());
                }
            }
        }
        ledger.clear();
    }

    synchronized Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("state", state);
        result.put("detail", detail);
        result.put("available", Boolean.valueOf(isAvailable()));
        result.put("ledger", ledger.snapshot());
        return result;
    }

    private static Class<?> findLoaded(Instrumentation instrumentation, String name) {
        for (Class<?> loaded : instrumentation.getAllLoadedClasses()) {
            if (name.equals(loaded.getName())) return loaded;
        }
        return null;
    }

    private static byte[] captureBaseline(Instrumentation instrumentation, final Class<?> target) throws Exception {
        final AtomicReference<byte[]> captured = new AtomicReference<byte[]>();
        ClassFileTransformer capture = new ClassFileTransformer() {
            @Override
            public byte[] transform(
                ClassLoader loader,
                String className,
                Class<?> classBeingRedefined,
                ProtectionDomain protectionDomain,
                byte[] classfileBuffer) {
                if (classBeingRedefined == target) captured.compareAndSet(null, classfileBuffer.clone());
                return null;
            }
        };
        instrumentation.addTransformer(capture, true);
        try {
            instrumentation.retransformClasses(target);
        } finally {
            instrumentation.removeTransformer(capture);
        }
        byte[] bytes = captured.get();
        if (bytes == null) throw new IllegalStateException("Instrumentation did not expose baseline bytes");
        return bytes;
    }

    private static final class FixedTransformer implements ClassFileTransformer {
        private final Class<?> target;
        private final byte[] candidate;

        FixedTransformer(Class<?> target, byte[] candidate) {
            this.target = target;
            this.candidate = candidate.clone();
        }

        @Override
        public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer) {
            return classBeingRedefined == target ? candidate.clone() : null;
        }
    }

    private static final class Match {
        final HookPlan plan;
        final Class<?> target;
        final byte[] baseline;

        Match(HookPlan plan, Class<?> target, byte[] baseline) {
            this.plan = plan;
            this.target = target;
            this.baseline = baseline;
        }
    }
}
