package dev.mcrepl.universal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/** Small deterministic directed graph used to compose independently registered mapping edges. */
final class MappingGraph<T> {
    private final Map<String, List<Edge<T>>> outgoing =
        new LinkedHashMap<String, List<Edge<T>>>();
    private final Set<String> edgeIds = new HashSet<String>();

    void add(String id, String from, String to, int cost, T value) {
        requireName(id, "edge id");
        requireName(from, "edge source");
        requireName(to, "edge destination");
        if (cost <= 0) throw new IllegalArgumentException("mapping edge cost must be positive");
        if (!edgeIds.add(id)) throw new IllegalArgumentException("duplicate mapping edge id " + id);
        List<Edge<T>> edges = outgoing.get(from);
        if (edges == null) {
            edges = new ArrayList<Edge<T>>();
            outgoing.put(from, edges);
        }
        edges.add(new Edge<T>(id, from, to, cost, value));
    }

    Path<T> shortestPath(String from, String to) {
        requireName(from, "path source");
        requireName(to, "path destination");
        if (from.equals(to)) return new Path<T>(Collections.<Edge<T>>emptyList(), 0);

        PriorityQueue<State<T>> queue = new PriorityQueue<State<T>>(11, new Comparator<State<T>>() {
            @Override
            public int compare(State<T> left, State<T> right) {
                int result = Integer.compare(left.cost, right.cost);
                if (result != 0) return result;
                result = Integer.compare(left.edges.size(), right.edges.size());
                if (result != 0) return result;
                result = left.signature.compareTo(right.signature);
                if (result != 0) return result;
                return left.node.compareTo(right.node);
            }
        });
        queue.add(new State<T>(from, 0, "", Collections.<Edge<T>>emptyList()));
        Map<String, Score> best = new HashMap<String, Score>();

        while (!queue.isEmpty()) {
            State<T> state = queue.remove();
            Score score = new Score(state.cost, state.edges.size(), state.signature);
            Score known = best.get(state.node);
            if (known != null && known.compareTo(score) <= 0) continue;
            best.put(state.node, score);
            if (to.equals(state.node)) return new Path<T>(state.edges, state.cost);

            List<Edge<T>> edges = outgoing.get(state.node);
            if (edges == null) continue;
            for (Edge<T> edge : edges) {
                List<Edge<T>> path = new ArrayList<Edge<T>>(state.edges);
                path.add(edge);
                String signature = state.signature.isEmpty()
                    ? edge.id : state.signature + '\u0000' + edge.id;
                Score candidate = new Score(state.cost + edge.cost, path.size(), signature);
                Score destinationBest = best.get(edge.to);
                if (destinationBest != null && destinationBest.compareTo(candidate) <= 0) continue;
                queue.add(new State<T>(edge.to, candidate.cost, signature, path));
            }
        }
        return null;
    }

    private static void requireName(String value, String label) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(label + " is empty");
        }
    }

    static final class Edge<T> {
        final String id;
        final String from;
        final String to;
        final int cost;
        final T value;

        Edge(String id, String from, String to, int cost, T value) {
            this.id = id;
            this.from = from;
            this.to = to;
            this.cost = cost;
            this.value = value;
        }
    }

    static final class Path<T> {
        final List<Edge<T>> edges;
        final int cost;

        Path(List<Edge<T>> edges, int cost) {
            this.edges = Collections.unmodifiableList(new ArrayList<Edge<T>>(edges));
            this.cost = cost;
        }
    }

    private static final class State<T> {
        final String node;
        final int cost;
        final String signature;
        final List<Edge<T>> edges;

        State(String node, int cost, String signature, List<Edge<T>> edges) {
            this.node = node;
            this.cost = cost;
            this.signature = signature;
            this.edges = edges;
        }
    }

    private static final class Score implements Comparable<Score> {
        final int cost;
        final int edges;
        final String signature;

        Score(int cost, int edges, String signature) {
            this.cost = cost;
            this.edges = edges;
            this.signature = signature;
        }

        @Override
        public int compareTo(Score other) {
            int result = Integer.compare(cost, other.cost);
            if (result != 0) return result;
            result = Integer.compare(edges, other.edges);
            if (result != 0) return result;
            return signature.compareTo(other.signature);
        }
    }
}
