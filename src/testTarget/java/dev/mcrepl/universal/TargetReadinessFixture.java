package dev.mcrepl.universal;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

/** Regression for provisional startup identities becoming complete without being cached early. */
public final class TargetReadinessFixture {
    private TargetReadinessFixture() {}

    public static void main(String[] arguments) throws Exception {
        Map<String, Object> unknown = selection(false, "unknown", "mojang-obf:1.21.3:unknown");
        Map<String, Object> client = selection(true, "client", "mojang-obf:1.21.3:client");
        Map<String, Object> server =
            selection(true, "dedicated-server", "mojang-obf:1.21.3:dedicated-server");

        check(!TargetReadiness.isReady(unknown), "unknown side is provisional");
        check(TargetReadiness.isReady(client), "client identity is ready");
        check(TargetReadiness.isReady(server), "dedicated-server identity is ready");
        Map<String, Object> loaderOwned = selection(
            false, "client", "intermediary");
        @SuppressWarnings("unchecked")
        Map<String, Object> loaderTarget =
            (Map<String, Object>) loaderOwned.get("target");
        loaderTarget.put("loader", "fabric");
        check(TargetReadiness.isReady(loaderOwned),
            "recognized loader runtime is definitive Minecraft evidence");
        verifyStagedAwait(unknown, client, "client");
        verifyStagedAwait(unknown, server, "dedicated server");
        verifyTimeoutIsStable(unknown);
        verifyControlDoesNotCacheProvisional(unknown, client);
        System.out.println("PASS: target readiness and provisional-cache regression");
    }

    private static void verifyStagedAwait(
        Map<String, Object> unknown,
        final Map<String, Object> ready,
        String label) throws Exception {
        final int[] requests = {0};
        Map<String, Object> result = TargetReadiness.await(
            unknown,
            new TargetReadiness.Source() {
                @Override
                public Map<String, Object> target() {
                    requests[0]++;
                    return ready;
                }
            },
            1_000L);
        check(result == ready, label + " staged identity selected");
        check(requests[0] == 1, label + " polled exactly once");
    }

    private static void verifyTimeoutIsStable(Map<String, Object> unknown) throws Exception {
        try {
            TargetReadiness.await(
                unknown,
                new TargetReadiness.Source() {
                    @Override
                    public Map<String, Object> target() {
                        throw new AssertionError("zero-timeout source must not be called");
                    }
                },
                0L);
            throw new AssertionError("target-not-ready timeout expected");
        } catch (TargetReadiness.TargetNotReadyException expected) {
            check(expected.getMessage().startsWith("target-not-ready"),
                "stable target-not-ready marker");
            check(expected.getMessage().contains("distributionSide"),
                "timeout identifies the missing side");
        }
    }

    private static void verifyControlDoesNotCacheProvisional(
        Map<String, Object> unknown,
        Map<String, Object> ready) throws Exception {
        Control control = new Control("target-readiness-fixture");
        Method cache = Control.class.getDeclaredMethod("cacheTargetSelection", Map.class);
        cache.setAccessible(true);
        Field cached = Control.class.getDeclaredField("cachedTargetSelection");
        cached.setAccessible(true);

        cache.invoke(control, unknown);
        check(cached.get(control) == null, "provisional target is not cached");
        cache.invoke(control, ready);
        check(cached.get(control) != null, "ready target is cached");
    }

    private static Map<String, Object> selection(
        boolean minecraft,
        String side,
        String namespace) {
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", "1.21.3");
        target.put("minecraftVersionConfidence", "authoritative");
        target.put("loader", "vanilla");
        target.put("distributionSide", side);
        target.put("runtimeNamespace", namespace);
        Map<String, Object> selection = new LinkedHashMap<String, Object>();
        selection.put("ok", Boolean.TRUE);
        selection.put("protocol", Integer.valueOf(Bootstrap.PROTOCOL));
        selection.put("javaFeature", Integer.valueOf(25));
        selection.put("minecraft", Boolean.valueOf(minecraft));
        selection.put("target", target);
        return selection;
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
