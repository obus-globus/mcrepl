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
        String mode = "async";
        boolean replace = false;
        for (int index = 2; index < arguments.length; index++) {
            String argument = arguments[index];
            if (argument.startsWith("--mode=")) mode = argument.substring("--mode=".length());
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
        byte[] bundle = Files.readAllBytes(bundleFile.toPath());
        UniversalBundle.Selected selected = UniversalBundle.select(bundle, info);
        Map<String, Object> capable = CapabilityNegotiation.ensure(pid, selected.requirements, info);
        if (capable != info) selected = UniversalBundle.select(bundle, capable);
        System.err.println("[mcrepl] selected universal target=" + selected.selector
            + " sourceSha256=" + selected.sourceSha256);
        String path = "/exec?class=" + Main.encode(selected.entryClass)
            + "&method=run"
            + "&mode=" + Main.encode(mode)
            + (replace ? "&replace=true" : "");
        System.out.println(Main.request(
            pid, "POST", path, selected.submissionArchive, SubmissionArchive.CONTENT_TYPE));
    }

    private static Map<String, Object> requestTarget(String pid) throws Exception {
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
}
