package dev.mcrepl.universal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Shared running-Minecraft candidate discovery for the CLI and graphical injector. */
final class TargetCandidates {
    private TargetCandidates() {}

    static void usage() {
        System.out.println("Usage: java -jar mcrepl.jar candidates [--all]");
        System.out.println();
        System.out.println("List running JVMs that are likely Minecraft targets or already run mcREPL.");
        System.out.println("Pass --all to include other running JVMs, matching the UI's All JVMs view.");
        System.out.println();
        System.out.println("A PID argument of '+' selects the target only when exactly one filtered candidate exists.");
    }

    static void run(String[] arguments) {
        boolean showAll = false;
        if (arguments.length == 1 && "--all".equals(arguments[0])) showAll = true;
        else if (arguments.length != 0) {
            throw new IllegalArgumentException("candidates accepts only --all");
        }
        print(filtered(list(), showAll), showAll);
    }

    static String resolvePid(String supplied) {
        if (!"+".equals(supplied)) return supplied;
        return resolveAutomatic(filtered(list(), false));
    }

    static String resolveActivePid(String supplied) {
        if (!"+".equals(supplied)) return supplied;
        List<Candidate> active = new ArrayList<Candidate>();
        for (String pid : Discovery.recordedPids()) {
            if (Main.ping(pid)) active.add(new Candidate(pid, "mcREPL discovery record", false, true));
        }
        if (!active.isEmpty()) return resolveAutomatic(active);
        return resolvePid(supplied);
    }

    static String resolveAutomatic(List<Candidate> candidates) {
        if (candidates.size() == 1) return candidates.get(0).pid;
        if (candidates.isEmpty()) {
            throw new IllegalArgumentException(
                "PID + matched no Minecraft JVM candidates; run 'candidates' or pass an explicit PID");
        }
        StringBuilder pids = new StringBuilder();
        for (Candidate candidate : candidates) {
            if (pids.length() != 0) pids.append(", ");
            pids.append(candidate.pid);
        }
        throw new IllegalArgumentException(
            "PID + is ambiguous across " + candidates.size() + " Minecraft JVM candidates: " + pids
                + "; run 'candidates' or pass an explicit PID");
    }

    static List<Candidate> list() {
        List<Candidate> result = new ArrayList<Candidate>();
        String self = ProcessIds.current();
        for (JvmDiscovery.Jvm descriptor : JvmDiscovery.list()) {
            if (self.equals(descriptor.pid)) continue;
            String command = descriptor.command == null || descriptor.command.trim().isEmpty()
                ? "(command unavailable)" : descriptor.command;
            result.add(new Candidate(
                descriptor.pid,
                command,
                isLikelyMinecraftCommand(command),
                hasLiveDiscovery(descriptor.pid)));
        }
        Collections.sort(result, Candidate.ORDER);
        return result;
    }

    static List<Candidate> filtered(List<Candidate> candidates, boolean showAll) {
        List<Candidate> result = new ArrayList<Candidate>();
        for (Candidate candidate : candidates) {
            if (showAll || candidate.likelyMinecraft || candidate.active) result.add(candidate);
        }
        return result;
    }

    static boolean isLikelyMinecraftCommand(String command) {
        if (command == null) return false;
        String value = command.toLowerCase(Locale.ROOT);
        if (value.contains("dev.kostromdan.mods.crash_assistant")) return false;
        boolean launcherEntrypoint =
            value.contains("org.prismlauncher.entrypoint")
                || value.contains("org.multimc.entrypoint");
        boolean launcherParent = value.contains("[parent=")
            && (value.contains("prismlauncher") || value.contains("multimc"));
        return value.contains("minecraft")
            || launcherEntrypoint
            || launcherParent
            || value.contains("fabric-server-launch")
            || value.contains("knotclient")
            || value.contains("knotserver")
            || value.contains("forge")
            || value.contains("fmlloader")
            || value.contains("modlauncher")
            || value.contains("bootstraplauncher")
            || value.contains("launchwrapper")
            || value.matches(".*(^|[\\/ ])server\\.jar($| ).*");
    }

    private static boolean hasLiveDiscovery(String pid) {
        if (!Discovery.exists(pid)) return false;
        try {
            return pid.equals(Discovery.read(pid).getProperty("pid"));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void print(List<Candidate> candidates, boolean showAll) {
        if (candidates.isEmpty()) {
            System.out.println(showAll
                ? "No other running JVMs found."
                : "No Minecraft JVM candidates found. Use 'candidates --all' to show every JVM.");
            return;
        }
        int pidWidth = 3;
        for (Candidate candidate : candidates) pidWidth = Math.max(pidWidth, candidate.pid.length());
        System.out.println(pad("PID", pidWidth) + "  DETECTED          JAVA COMMAND");
        for (Candidate candidate : candidates) {
            System.out.println(pad(candidate.pid, pidWidth) + "  "
                + pad(candidate.detection(), 16) + "  " + candidate.command);
        }
    }

    private static String pad(String value, int width) {
        StringBuilder result = new StringBuilder(value);
        while (result.length() < width) result.append(' ');
        return result.toString();
    }

    static final class Candidate {
        static final Comparator<Candidate> ORDER = new Comparator<Candidate>() {
            @Override
            public int compare(Candidate left, Candidate right) {
                int rank = Integer.compare(right.rank(), left.rank());
                if (rank != 0) return rank;
                try {
                    return Long.compare(Long.parseLong(left.pid), Long.parseLong(right.pid));
                } catch (NumberFormatException ignored) {
                    return left.pid.compareTo(right.pid);
                }
            }
        };

        final String pid;
        final String command;
        final boolean likelyMinecraft;
        final boolean active;

        Candidate(String pid, String command, boolean likelyMinecraft, boolean active) {
            this.pid = pid;
            this.command = command;
            this.likelyMinecraft = likelyMinecraft;
            this.active = active;
        }

        int rank() {
            return active ? 2 : likelyMinecraft ? 1 : 0;
        }

        String detection() {
            if (active) return "mcREPL active";
            return likelyMinecraft ? "Minecraft likely" : "Other JVM";
        }

        String summary() {
            String window = annotation(command, "[window=");
            if (window != null) return window;
            String value = command.toLowerCase(Locale.ROOT);
            if (value.contains("org.prismlauncher.entrypoint")) return "Prism Launcher Minecraft";
            if (value.contains("org.multimc.entrypoint")) return "MultiMC Minecraft";
            if (value.contains("knotclient")) return "Fabric client";
            if (value.contains("knotserver")) return "Fabric server";
            if (value.contains("net.minecraft.client.main.main")) return "Minecraft client";
            if (value.contains("gradledaemon")) return "Gradle daemon";
            if (command.length() <= 72) return command;
            return command.substring(0, 69) + "…";
        }

        private static String annotation(String command, String marker) {
            String lower = command.toLowerCase(Locale.ROOT);
            int start = lower.lastIndexOf(marker);
            if (start < 0) return null;
            start += marker.length();
            int end = command.indexOf(']', start);
            if (end <= start) return null;
            return command.substring(start, end);
        }
    }
}
