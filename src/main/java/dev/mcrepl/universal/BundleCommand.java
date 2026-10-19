package dev.mcrepl.universal;

import java.io.File;
import java.nio.file.Files;
import java.util.Map;

/** JRE-safe selection and execution of a precompiled universal REPL bundle. */
final class BundleCommand {
    private BundleCommand() {}

    static void run(String[] arguments) throws Exception {
        execute(prepare(arguments, "run"));
    }

    static Prepared prepare(String[] arguments, String command) throws Exception {
        Options options = Options.parse(arguments, command);
        String pid = TargetCandidates.resolveActivePid(options.pid);
        Map<String, Object> initial = requestTarget(pid);
        Map<String, Object> info = TargetReadiness.await(
            initial,
            new TargetReadiness.Source() {
                @Override
                public Map<String, Object> target() throws Exception {
                    return requestTarget(pid);
                }
            },
            TargetReadiness.BUNDLE_WAIT_MILLIS);
        byte[] bundle = Files.readAllBytes(options.bundleFile.toPath());
        UniversalBundle.Selected selected = UniversalBundle.select(bundle, info);
        return new Prepared(options, pid, bundle, info, selected);
    }

    static void execute(Prepared prepared) throws Exception {
        System.out.println(execute(prepared, prepared.options.replace, null));
    }

    /** {@code installedMode} is the lane of an already-inspected installed generation, if known. */
    static String execute(Prepared prepared, boolean replace, String installedMode) throws Exception {
        UniversalBundle.Selected selected = prepared.selected;
        Map<String, Object> capable = CapabilityNegotiation.ensure(
            prepared.pid, selected.requirements, prepared.info);
        if (capable != prepared.info) {
            selected = UniversalBundle.select(prepared.bundle, capable);
        }
        System.err.println("[mcrepl] selected universal target=" + selected.selector
            + " sourceSha256=" + selected.sourceSha256);
        String mode = ExecutionModes.select(
            prepared.pid, selected.entryClass, prepared.options.mode,
            selected.declaredMode, replace, installedMode);
        String path = "/exec?class=" + Main.encode(selected.entryClass)
            + "&method=run"
            + "&mode=" + Main.encode(mode)
            + (replace ? "&replace=true" : "");
        return Main.submitArchive(prepared.pid, path, selected.submissionArchive);
    }

    static Map<String, Object> requestTarget(String pid) throws Exception {
        Map<String, Object> info =
            Json.decodeObject(Main.request(pid, "GET", "/target", null));
        Object protocol = info.get("protocol");
        if (!(protocol instanceof Number)
            || ((Number) protocol).intValue() < Bootstrap.PROTOCOL) {
            throw new IllegalArgumentException(
                "target protocol " + protocol + " cannot accept this bundle; expected "
                    + Bootstrap.PROTOCOL + " (attach the current mcrepl.jar first)");
        }
        return info;
    }

    static final class Options {
        final String pid;
        final File bundleFile;
        /** Explicit --mode, or null to use @ReplMode / the installed lane / async. */
        final String mode;
        final boolean replace;

        private Options(String pid, File bundleFile, String mode, boolean replace) {
            this.pid = pid;
            this.bundleFile = bundleFile;
            this.mode = mode;
            this.replace = replace;
        }

        static Options parse(String[] arguments, String command) throws Exception {
            if (arguments.length < 2) {
                throw new IllegalArgumentException(
                    command + " bundle requires <pid|+> <file.mcrepl>");
            }
            File bundleFile = new File(arguments[1]).getCanonicalFile();
            if (!bundleFile.isFile()
                || !bundleFile.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".mcrepl")) {
                throw new IllegalArgumentException("universal bundle not found: " + bundleFile);
            }
            String mode = null;
            boolean replace = false;
            for (int index = 2; index < arguments.length; index++) {
                String argument = arguments[index];
                if (argument.startsWith("--mode=")) {
                    mode = argument.substring("--mode=".length());
                } else if ("--replace".equals(argument)) {
                    if (!"run".equals(command)) {
                        throw new IllegalArgumentException(
                            "--replace applies to run, not " + command);
                    }
                    replace = true;
                } else {
                    throw new IllegalArgumentException(
                        "unknown bundle execution option: " + argument);
                }
            }
            if (mode != null) ExecutionModes.require(mode);
            if (bundleFile.length() <= 0L
                || bundleFile.length() > UniversalBundle.MAX_BUNDLE_BYTES) {
                throw new IllegalArgumentException(
                    "bundle size is outside 1.." + UniversalBundle.MAX_BUNDLE_BYTES);
            }
            return new Options(arguments[0], bundleFile, mode, replace);
        }
    }

    static final class Prepared {
        final Options options;
        final String pid;
        final byte[] bundle;
        final Map<String, Object> info;
        final UniversalBundle.Selected selected;

        private Prepared(
            Options options,
            String pid,
            byte[] bundle,
            Map<String, Object> info,
            UniversalBundle.Selected selected) {
            this.options = options;
            this.pid = pid;
            this.bundle = bundle;
            this.info = info;
            this.selected = selected;
        }
    }
}
