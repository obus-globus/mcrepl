package dev.mcrepl.universal;

import java.io.File;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Map;

/** CLI operations for inspecting, removing, and explicitly toggling resident REPLs. */
final class LifecycleCommand {
    private LifecycleCommand() {}

    static void installed(String pidArgument) throws Exception {
        String pid = TargetCandidates.resolveActivePid(pidArgument);
        System.out.println(Main.request(pid, "GET", "/installed", null));
    }

    static void uninstall(String[] arguments) throws Exception {
        if (arguments.length < 2 || arguments.length > 3) {
            throw new IllegalArgumentException(
                "uninstall requires <pid|+> <entry-class|source.java|bundle.mcrepl>"
                    + " [--class=<binary-name>]");
        }
        String explicitClass = null;
        if (arguments.length == 3) {
            String option = arguments[2];
            if (!option.startsWith("--class=") || option.length() == "--class=".length()) {
                throw new IllegalArgumentException("unknown uninstall option: " + option);
            }
            explicitClass = option.substring("--class=".length());
        }
        String identity = identity(arguments[1], explicitClass);
        String pid = TargetCandidates.resolveActivePid(arguments[0]);
        System.out.println(Main.lifecycleRequest(
            pid, "/uninstall?class=" + Main.encode(identity)));
    }

    static void toggle(String[] arguments) throws Exception {
        if (arguments.length < 2) {
            throw new IllegalArgumentException(
                "toggle requires <pid|+> <source.java|bundle.mcrepl>");
        }
        if (bundlePath(arguments[1])) {
            BundleCommand.Options options = BundleCommand.Options.parse(arguments, "toggle");
            String identity = UniversalBundle.entryClass(
                Files.readAllBytes(options.bundleFile.toPath()));
            String pid = TargetCandidates.resolveActivePid(options.pid);
            String removed = uninstallIfPresent(pid, identity);
            if (removed != null) {
                System.out.println(removed);
                return;
            }
            String[] exact = arguments.clone();
            exact[0] = pid;
            BundleCommand.execute(BundleCommand.prepare(exact, "toggle"));
            return;
        }

        SourceCommand.Options options =
            SourceCommand.Options.parse(arguments, true, "toggle");
        String identity = options.className == null
            ? SubmissionCompiler.inferEntryClass(options.source)
            : options.className;
        String pid = TargetCandidates.resolveActivePid(options.pid);
        String removed = uninstallIfPresent(pid, identity);
        if (removed != null) {
            System.out.println(removed);
            return;
        }
        options.pid = pid;
        SourceCommand.run(options, true);
    }

    private static String uninstallIfPresent(String pid, String identity) throws Exception {
        String response = Main.lifecycleRequest(
            pid, "/uninstall?class=" + Main.encode(identity) + "&ifPresent=true");
        Map<String, Object> decoded = Json.decodeObject(response);
        String status = String.valueOf(decoded.get("status"));
        if ("uninstalled".equals(status)) return response;
        if ("not-installed".equals(status)) return null;
        throw new IllegalStateException(
            "conditional uninstall returned unexpected status " + status + ": " + response);
    }

    static String identity(String argument, String explicitClass) throws Exception {
        if (bundlePath(argument)) {
            if (explicitClass != null) {
                throw new IllegalArgumentException(
                    "--class applies to Java source, not universal bundles");
            }
            File bundle = new File(argument).getCanonicalFile();
            if (!bundle.isFile()) {
                throw new IllegalArgumentException("universal bundle not found: " + bundle);
            }
            return UniversalBundle.entryClass(Files.readAllBytes(bundle.toPath()));
        }
        if (sourcePath(argument) || looksLikePath(argument)) {
            File source = new File(argument).getCanonicalFile();
            if (!source.isFile()) {
                throw new IllegalArgumentException("source not found: " + source);
            }
            if (!sourcePath(source.getName())) {
                throw new IllegalArgumentException(
                    "lifecycle artifact must be .java or .mcrepl: " + source);
            }
            return explicitClass == null
                ? SubmissionCompiler.inferEntryClass(source)
                : explicitClass;
        }
        if (explicitClass != null) {
            throw new IllegalArgumentException(
                "--class is unnecessary when an entry-class identity is supplied");
        }
        if (argument == null || argument.trim().isEmpty()) {
            throw new IllegalArgumentException("entry-class identity is empty");
        }
        return argument;
    }

    /**
     * Binary class names never contain separators. Existence is deliberately not consulted: a
     * REPL's sidecar directory (for example {@code PerfRepl/}) shares the bare identity's name.
     */
    private static boolean looksLikePath(String argument) {
        return argument != null && (argument.indexOf('/') >= 0 || argument.indexOf('\\') >= 0);
    }

    private static boolean sourcePath(String argument) {
        return argument != null
            && argument.toLowerCase(Locale.ROOT).endsWith(".java");
    }

    private static boolean bundlePath(String argument) {
        return argument != null
            && argument.toLowerCase(Locale.ROOT).endsWith(".mcrepl");
    }
}
