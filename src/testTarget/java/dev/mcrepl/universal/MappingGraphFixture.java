package dev.mcrepl.universal;

import java.util.Arrays;

/** Adversarial proof of weighted, deterministic mapping-route selection. */
public final class MappingGraphFixture {
    private MappingGraphFixture() {}

    public static void main(String[] arguments) {
        MappingGraph<String> weighted = new MappingGraph<String>();
        weighted.add("direct", "source", "runtime", 7, "direct");
        weighted.add("source-middle", "source", "middle", 1, "first");
        weighted.add("middle-runtime", "middle", "runtime", 1, "second");
        weighted.add("middle-source-cycle", "middle", "source", 1, "cycle");
        MappingGraph.Path<String> cheapest = weighted.shortestPath("source", "runtime");
        check(cheapest != null && cheapest.cost == 2, "weighted shortest path");
        check(cheapest.edges.size() == 2
            && "source-middle".equals(cheapest.edges.get(0).id)
            && "middle-runtime".equals(cheapest.edges.get(1).id), "selected edge sequence");
        check(weighted.shortestPath("missing", "runtime") == null, "unreachable target");
        check(weighted.shortestPath("source", "source").edges.isEmpty(), "identity path");

        MappingGraph<String> tied = new MappingGraph<String>();
        tied.add("z-first", "source", "z", 1, "z");
        tied.add("z-last", "z", "runtime", 1, "z");
        tied.add("a-first", "source", "a", 1, "a");
        tied.add("a-last", "a", "runtime", 1, "a");
        MappingGraph.Path<String> deterministic = tied.shortestPath("source", "runtime");
        check(Arrays.asList("a-first", "a-last").equals(Arrays.asList(
            deterministic.edges.get(0).id, deterministic.edges.get(1).id)),
            "lexical deterministic tie break");

        rejects(new Runnable() {
            @Override public void run() {
                MappingGraph<String> graph = new MappingGraph<String>();
                graph.add("same", "a", "b", 1, "one");
                graph.add("same", "b", "c", 1, "two");
            }
        }, "duplicate mapping edge id", "duplicate edge id");
        rejects(new Runnable() {
            @Override public void run() {
                new MappingGraph<String>().add("bad", "a", "b", 0, "bad");
            }
        }, "positive", "non-positive edge cost");
        System.out.println("PASS: deterministic weighted mapping graph");
    }

    private static void rejects(Runnable action, String message, String label) {
        try {
            action.run();
            throw new AssertionError("failed: " + label);
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains(message), label + " message");
        }
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
