package dev.mcrepl.universal;

/** CLI operations for inspecting and explicitly removing resident REPLs. */
final class LifecycleCommand {
    private LifecycleCommand() {}

    static void installed(String pidArgument) throws Exception {
        String pid = TargetCandidates.resolveActivePid(pidArgument);
        System.out.println(Main.request(pid, "GET", "/installed", null));
    }

    static void uninstall(String pidArgument, String identity) throws Exception {
        String pid = TargetCandidates.resolveActivePid(pidArgument);
        System.out.println(Main.lifecycleRequest(
            pid, "/uninstall?class=" + Main.encode(identity)));
    }
}
