package dev.mcrepl.universal;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.IllegalClassFormatException;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private HookPlan installedPlan;
    private ComposingTransformer transformer;
    private boolean transformerRegistered;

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
        Map<String, List<Class<?>>> loadedByName;
        try {
            loadedByName = indexLoadedTargets(supplied);
            IdentityHashMap<Class<?>, Boolean> seen = new IdentityHashMap<Class<?>, Boolean>();
            List<Class<?>> modifiable = new ArrayList<Class<?>>();
            for (List<Class<?>> loadedTargets : loadedByName.values()) {
                for (Class<?> loaded : loadedTargets) {
                    String description = describe(loaded);
                    if (!loadedNames.contains(description)) loadedNames.add(description);
                    if (supplied.isModifiableClass(loaded) && seen.put(loaded, Boolean.TRUE) == null) {
                        modifiable.add(loaded);
                    }
                }
            }
            if (loadedNames.isEmpty()) {
                state = "waiting";
                detail = "target class is not loaded: " + targetNames();
                return;
            }
            if (modifiable.isEmpty()) {
                state = "unsupported";
                detail = "loaded target class is not modifiable: " + loadedNames;
                return;
            }
            if (modifiable.size() == 1) {
                install(supplied, modifiable.get(0), null);
                return;
            }
            for (HookPlan candidate : plans) {
                List<Class<?>> loadedTargets = loadedByName.get(candidate.targetClassName);
                if (loadedTargets == null) continue;
                for (Class<?> loaded : loadedTargets) {
                    if (!supplied.isModifiableClass(loaded)) continue;
                    byte[] baseline = baselines.get(loaded);
                    if (baseline == null) {
                        baseline = captureBaseline(supplied, loaded);
                        baselines.put(loaded, baseline);
                    }
                    if (candidate.matches(baseline)) matches.add(new Match(candidate, loaded));
                }
            }
        } catch (Throwable failure) {
            state = "failed";
            detail = failure.getClass().getName() + ": " + String.valueOf(failure.getMessage());
            return;
        }
        if (matches.isEmpty()) {
            state = "unsupported";
            detail = "no exact hook shape matched; tried " + planIds();
            return;
        }
        HookPlan selectedPlan = selectUniqueStrongestPlan(matchPlans(matches));
        if (selectedPlan == null) {
            state = "unsupported";
            detail = "ambiguous strongest exact hook evidence; matched " + matchIds(matches);
            return;
        }

        for (Match candidate : matches) {
            if (candidate.plan == selectedPlan) {
                install(supplied, candidate.target, selectedPlan);
                return;
            }
        }
    }

    private void install(Instrumentation supplied, Class<?> loadedTarget, HookPlan knownPlan) {
        try {
            BootstrapBridge.install(supplied);
            ComposingTransformer published = knownPlan == null
                ? new ComposingTransformer(loadedTarget, plansFor(loadedTarget))
                : new ComposingTransformer(loadedTarget, knownPlan);
            supplied.addTransformer(published, true);
            boolean committed = false;
            try {
                supplied.retransformClasses(loadedTarget);
                Transformation publishedBytes = published.latest();
                if (publishedBytes == null) {
                    Throwable transformFailure = published.failure();
                    if (transformFailure != null) throw new IllegalStateException(
                        "hook transformer rejected the live class bytes", transformFailure);
                    throw new IllegalStateException("hook transformer did not observe the target retransformation");
                }
                HookPlan plan = published.plan();
                if (plan == null) throw new IllegalStateException("hook transformer selected no exact plan");

                ledger.installed(plan, loadedTarget, publishedBytes.input, publishedBytes.output);
                instrumentation = supplied;
                target = loadedTarget;
                installedPlan = plan;
                transformer = published;
                transformerRegistered = true;
                committed = true;
            } finally {
                if (!committed) {
                    supplied.removeTransformer(published);
                    if (published.latest() != null) {
                        try { supplied.retransformClasses(loadedTarget); } catch (Throwable ignored) {}
                    }
                }
            }
            HookPlan plan = published.plan();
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

    private List<HookPlan> plansFor(Class<?> loadedTarget) {
        List<HookPlan> result = new ArrayList<HookPlan>();
        String name = loadedTarget.getName();
        for (HookPlan plan : plans) if (name.equals(plan.targetClassName)) result.add(plan);
        return result;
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

    private static List<HookPlan> matchPlans(List<Match> matches) {
        List<HookPlan> result = new ArrayList<HookPlan>();
        for (Match match : matches) result.add(match.plan);
        return result;
    }

    static HookPlan selectUniqueStrongestPlan(List<HookPlan> matches) {
        HookPlan selected = null;
        int strongest = Integer.MIN_VALUE;
        boolean tied = false;
        for (HookPlan candidate : matches) {
            int priority = candidate.evidencePriority();
            if (priority > strongest) {
                strongest = priority;
                selected = candidate;
                tied = false;
            } else if (priority == strongest) {
                tied = true;
            }
        }
        return selected != null && !tied ? selected : null;
    }

    synchronized boolean isAvailable() {
        return transformer != null && transformerRegistered && transformer.failure() == null
            && "installed".equals(state);
    }

    synchronized boolean stop() {
        ComposingTransformer currentTransformer = transformer;
        Instrumentation currentInstrumentation = instrumentation;
        Class<?> currentTarget = target;
        HookPlan currentPlan = installedPlan;
        if (currentTransformer == null || currentInstrumentation == null || currentTarget == null
            || currentPlan == null) return true;
        try {
            if (transformerRegistered) {
                if (!currentInstrumentation.removeTransformer(currentTransformer)) {
                    throw new IllegalStateException("Instrumentation did not remove the mcREPL transformer");
                }
                transformerRegistered = false;
            }
            if (!currentInstrumentation.isModifiableClass(currentTarget)) {
                throw new IllegalStateException("target class is no longer modifiable: " + currentTarget.getName());
            }
            byte[] restored = captureBaseline(currentInstrumentation, currentTarget);
            if (currentPlan.hasBridgeCall(restored)) {
                throw new IllegalStateException("mcREPL bridge call remains after transformer removal");
            }
            ledger.restored(restored);
            transformer = null;
            instrumentation = null;
            target = null;
            installedPlan = null;
            state = "stopped";
            detail = "hook removed; retransformation verified that the mcREPL bridge is absent";
            return true;
        } catch (Throwable failure) {
            state = "restore-failed";
            detail = failure.getClass().getName() + ": " + String.valueOf(failure.getMessage());
            return false;
        }
    }

    synchronized Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        Throwable transformFailure = transformer == null ? null : transformer.failure();
        result.put("state", transformFailure == null ? state : "transform-rejected");
        result.put("detail", transformFailure == null ? detail
            : transformFailure.getClass().getName() + ": " + String.valueOf(transformFailure.getMessage()));
        result.put("available", Boolean.valueOf(isAvailable()));
        if (installedPlan != null) result.put("plan", installedPlan.id);
        result.put("ledger", ledger.snapshot());
        return result;
    }

    private Map<String, List<Class<?>>> indexLoadedTargets(Instrumentation instrumentation) {
        Set<String> targetNames = new HashSet<String>();
        for (HookPlan plan : plans) targetNames.add(plan.targetClassName);
        Map<String, List<Class<?>>> result = new HashMap<String, List<Class<?>>>();
        for (Class<?> loaded : instrumentation.getAllLoadedClasses()) {
            String name = loaded.getName();
            if (!targetNames.contains(name)) continue;
            List<Class<?>> matches = result.get(name);
            if (matches == null) {
                matches = new ArrayList<Class<?>>();
                result.put(name, matches);
            }
            matches.add(loaded);
        }
        return result;
    }

    private static String describe(Class<?> loaded) {
        ClassLoader loader = loaded.getClassLoader();
        return loaded.getName() + " via " + (loader == null ? "bootstrap"
            : loader.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(loader)));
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

    private static final class ComposingTransformer implements ClassFileTransformer {
        private final Class<?> target;
        private final List<HookPlan> candidates;
        private volatile HookPlan plan;
        private volatile Transformation latest;
        private volatile Throwable failure;

        ComposingTransformer(Class<?> target, HookPlan plan) {
            this.target = target;
            this.candidates = null;
            this.plan = plan;
        }

        ComposingTransformer(Class<?> target, List<HookPlan> candidates) {
            this.target = target;
            this.candidates = new ArrayList<HookPlan>(candidates);
        }

        @Override
        public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer) throws IllegalClassFormatException {
            if (classBeingRedefined != target || classfileBuffer == null) return null;
            try {
                byte[] input = classfileBuffer.clone();
                HookPlan selected = plan;
                if (selected == null) {
                    List<HookPlan> matches = new ArrayList<HookPlan>();
                    for (HookPlan candidate : candidates) {
                        if (candidate.matches(input)) matches.add(candidate);
                    }
                    selected = selectUniqueStrongestPlan(matches);
                    if (selected == null) {
                        failure = new IllegalStateException(matches.isEmpty()
                            ? "no exact hook shape matched"
                            : "ambiguous strongest exact hook evidence");
                        return null;
                    }
                    plan = selected;
                }
                if (selected.hasBridgeCall(input)) {
                    latest = new Transformation(input, input);
                    failure = null;
                    return null;
                }
                // Exact evidence selects the plan for the installing retransformation only. Later
                // retransformations (a post-load Mixin on the same class, for example) may change
                // the call shapes that evidence counts; rejecting them would silently drop the hook.
                if (latest == null && !selected.matches(input)) {
                    failure = new IllegalStateException(
                        "live bytes no longer match exact hook plan " + selected.id);
                    return null;
                }
                byte[] output = selected.prepare(input);
                StructuralVerifier.verifyMethodBodyOnly(input, output);
                latest = new Transformation(input, output);
                failure = null;
                return output;
            } catch (Throwable transformFailure) {
                failure = transformFailure;
                return null;
            }
        }

        Transformation latest() {
            return latest;
        }

        Throwable failure() {
            return failure;
        }

        HookPlan plan() {
            return plan;
        }
    }

    private static final class Transformation {
        final byte[] input;
        final byte[] output;

        Transformation(byte[] input, byte[] output) {
            this.input = input.clone();
            this.output = output.clone();
        }
    }

    private static final class Match {
        final HookPlan plan;
        final Class<?> target;

        Match(HookPlan plan, Class<?> target) {
            this.plan = plan;
            this.target = target;
        }
    }
}
