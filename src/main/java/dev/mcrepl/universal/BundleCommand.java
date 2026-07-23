package dev.mcrepl.universal;

import java.io.File;
import java.nio.file.Files;
import java.util.Map;

/** JRE-safe selection and execution of a precompiled universal REPL bundle. */
final class BundleCommand {
    private BundleCommand() {}

    static void run(String[] arguments) throws Exception {
        if (arguments.length < 2) throw new IllegalArgumentException("run bundle requires <pid|+> <file.mcrepl>");
        File bundleFile = new File(arguments[1]);
        if (!bundleFile.isFile() || !bundleFile.getName().endsWith(".mcrepl")) {
            throw new IllegalArgumentException("universal bundle not found: " + bundleFile);
        }
        String method = "run";
        String mode = "async";
        boolean replace = false;
        for (int index = 2; index < arguments.length; index++) {
            String argument = arguments[index];
            if (argument.startsWith("--method=")) method = argument.substring("--method=".length());
            else if (argument.startsWith("--mode=")) mode = argument.substring("--mode=".length());
            else if ("--replace".equals(argument)) replace = true;
            else throw new IllegalArgumentException("unknown bundle execution option: " + argument);
        }
        if (!"async".equals(mode) && !"client-main".equals(mode) && !"server-main".equals(mode)) {
            throw new IllegalArgumentException("unsupported execution mode: " + mode);
        }
        if (bundleFile.length() <= 0L || bundleFile.length() > UniversalBundle.MAX_BUNDLE_BYTES) {
            throw new IllegalArgumentException("bundle size is outside 1.." + UniversalBundle.MAX_BUNDLE_BYTES);
        }
        String pid = TargetCandidates.resolveActivePid(arguments[0]);
        Map<String, Object> info = Json.decodeObject(Main.request(pid, "GET", "/target", null));
        byte[] bundle = Files.readAllBytes(bundleFile.toPath());
        UniversalBundle.Selected selected = UniversalBundle.select(bundle, info);
        Map<String, Object> capable = CapabilityNegotiation.ensure(pid, selected.requirements, info);
        if (capable != info) selected = UniversalBundle.select(bundle, capable);
        System.err.println("[mcrepl] selected universal target=" + selected.selector
            + " sourceSha256=" + selected.sourceSha256);
        if (replace) LifecycleCommand.uninstallIfPresent(pid, selected.entryClass);
        String path = "/exec?class=" + Main.encode(selected.entryClass)
            + "&method=" + Main.encode(method)
            + "&mode=" + Main.encode(mode);
        System.out.println(Main.request(
            pid, "POST", path, selected.submissionArchive, SubmissionArchive.CONTENT_TYPE));
    }
}
