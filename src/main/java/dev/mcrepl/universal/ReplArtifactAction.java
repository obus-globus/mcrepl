package dev.mcrepl.universal;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Shared content-aware install/update/toggle behavior for graphical artifact drops. */
final class ReplArtifactAction {
    private ReplArtifactAction() {}

    static Result apply(String pid, File artifact) throws Exception {
        Prepared prepared = prepare(pid, artifact);
        Snapshot snapshot = installed(pid);
        Decision decision = decide(snapshot, prepared.identity, prepared.payloadSha256);
        if (decision == Decision.UNINSTALL) {
            String response = Main.lifecycleRequest(
                pid, "/uninstall?class=" + Main.encode(prepared.identity));
            return new Result(Action.UNINSTALLED, prepared.identity, response);
        }
        // A drop has no --mode: @ReplMode decides, else a replacement keeps the installed lane.
        Installed current = snapshot.find(prepared.identity);
        String response = prepared.execute(
            decision == Decision.REPLACE, current == null ? null : current.executionMode);
        Map<String, Object> decoded = Json.decodeObject(response);
        if (!Boolean.TRUE.equals(decoded.get("installed"))) {
            return new Result(Action.EXECUTED, prepared.identity, response);
        }
        return new Result(
            decision == Decision.REPLACE ? Action.UPDATED : Action.INSTALLED,
            prepared.identity,
            response);
    }

    static Prepared prepare(String pid, File artifact) throws Exception {
        File exact = artifact.getCanonicalFile();
        String lower = exact.getName().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".mcrepl")) {
            final BundleCommand.Prepared bundle = BundleCommand.prepare(
                new String[] {pid, exact.getPath()}, "run");
            return new Prepared(
                bundle.selected.entryClass,
                SourceCommand.sha256(bundle.selected.submissionArchive)) {
                @Override
                String execute(boolean replace, String installedMode) throws Exception {
                    return BundleCommand.execute(bundle, replace, installedMode);
                }
            };
        }
        if (lower.endsWith(".java")) {
            SourceCommand.Options options = SourceCommand.Options.parse(
                new String[] {pid, exact.getPath()}, true, "run");
            final SourceCommand.Prepared source = SourceCommand.prepare(options);
            return new Prepared(source.entryClass, source.archiveSha256) {
                @Override
                String execute(boolean replace, String installedMode) throws Exception {
                    return SourceCommand.execute(source, replace, installedMode);
                }
            };
        }
        throw new IllegalArgumentException(
            "dropped artifact must end in .java or .mcrepl: " + exact);
    }

    static Snapshot installed(String pid) throws Exception {
        Map<String, Object> root = Json.decodeObject(
            Main.request(pid, "GET", "/installed", null));
        Object raw = root.get("installed");
        if (!(raw instanceof List)) {
            throw new IllegalArgumentException("installed response has no installed array");
        }
        List<Installed> records = new ArrayList<Installed>();
        for (Object value : (List<?>) raw) {
            if (!(value instanceof Map)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> record = (Map<String, Object>) value;
            String identity = string(record.get("identity"));
            if (identity == null) continue;
            records.add(new Installed(
                identity,
                string(record.get("state")),
                string(record.get("executionMode")),
                string(record.get("payloadSha256")),
                number(record.get("generation")),
                Boolean.TRUE.equals(record.get("cleanup"))));
        }
        return new Snapshot(
            string(root.get("lifecycleState")),
            Collections.unmodifiableList(records));
    }

    static Decision decide(Snapshot snapshot, String identity, String payloadSha256) {
        Installed current = snapshot.find(identity);
        if (current == null) return Decision.INSTALL;
        return payloadSha256.equals(current.payloadSha256)
            ? Decision.UNINSTALL : Decision.REPLACE;
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static long number(Object value) {
        return value instanceof Number ? ((Number) value).longValue() : -1L;
    }

    enum Decision {
        INSTALL,
        REPLACE,
        UNINSTALL
    }

    enum Action {
        INSTALLED("Installed"),
        UPDATED("Updated"),
        UNINSTALLED("Uninstalled"),
        EXECUTED("Executed one-shot");

        final String label;

        Action(String label) {
            this.label = label;
        }
    }

    static final class Result {
        final Action action;
        final String identity;
        final String response;

        Result(Action action, String identity, String response) {
            this.action = action;
            this.identity = identity;
            this.response = response;
        }
    }

    static abstract class Prepared {
        final String identity;
        final String payloadSha256;

        Prepared(String identity, String payloadSha256) {
            this.identity = identity;
            this.payloadSha256 = payloadSha256;
        }

        abstract String execute(boolean replace, String installedMode) throws Exception;
    }

    static final class Snapshot {
        final String lifecycleState;
        final List<Installed> installed;

        Snapshot(String lifecycleState, List<Installed> installed) {
            this.lifecycleState = lifecycleState;
            this.installed = installed;
        }

        Installed find(String identity) {
            for (Installed record : installed) {
                if (record.identity.equals(identity)) return record;
            }
            return null;
        }
    }

    static final class Installed {
        final String identity;
        final String state;
        final String executionMode;
        final String payloadSha256;
        final long generation;
        final boolean cleanup;

        Installed(
            String identity,
            String state,
            String executionMode,
            String payloadSha256,
            long generation,
            boolean cleanup) {
            this.identity = identity;
            this.state = state;
            this.executionMode = executionMode;
            this.payloadSha256 = payloadSha256;
            this.generation = generation;
            this.cleanup = cleanup;
        }
    }
}
