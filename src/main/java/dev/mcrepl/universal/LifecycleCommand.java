package dev.mcrepl.universal;

import java.util.Map;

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

    static void uninstallIfPresent(String pid, String identity) throws Exception {
        String response = Main.lifecycleRequest(
            pid, "/uninstall?class=" + Main.encode(identity) + "&ifPresent=true");
        Map<String, Object> decoded = Json.decodeObject(response);
        if ("uninstalled".equals(decoded.get("status"))) {
            System.err.println("[mcrepl] replaced previous installation " + identity);
        }
    }
}
