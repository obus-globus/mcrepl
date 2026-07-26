package dev.mcrepl.universal;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Focused non-GUI regression for JVM command classification. */
public final class InjectorUiDiscoveryFixture {
    private InjectorUiDiscoveryFixture() {}

    public static void main(String[] arguments) throws Exception {
        expect(true, "net.minecraft.client.main.Main");
        expect(true, "net.fabricmc.loader.impl.launch.knot.KnotClient");
        expect(true, "org.prismlauncher.EntryPoint");
        expect(true, "org.multimc.EntryPoint");
        expect(true, "javaw.exe [parent=C:\\Games\\PrismLauncher\\prismlauncher.exe]");
        expect(true, "java [parent=/opt/multimc/multimc]");
        expect(true, "javaw.exe [window=Minecraft 1.7.10]");
        expect(true, "cpw.mods.bootstraplauncher.BootstrapLauncher");
        expect(true, "fabric-server-launch.jar nogui");
        expect(true, "-jar server.jar nogui");
        expect(false, "C:\\Games\\PrismLauncher\\libraries\\helper.jar "
            + "dev.kostromdan.mods.crash_assistant.app.class_loading.Boot -recursiveStart");
        expect(false, "C:\\Games\\PrismLauncher\\libraries\\helper.jar com.example.Helper");
        expect(false, "org.gradle.launcher.daemon.bootstrap.GradleDaemon 9.3.1");
        expect(false, "com.intellij.idea.Main");
        expect(false, null);

        TargetCandidates.Candidate other = candidate("300", false, false);
        TargetCandidates.Candidate likely = candidate("200", true, false);
        TargetCandidates.Candidate active = candidate("400", false, true);
        List<TargetCandidates.Candidate> candidates =
            new ArrayList<TargetCandidates.Candidate>(Arrays.asList(other, likely, active));
        Collections.sort(candidates, TargetCandidates.Candidate.ORDER);
        check(candidates.get(0) == active, "active candidate sorts first");
        check(candidates.get(1) == likely, "likely candidate sorts before other JVM");

        List<TargetCandidates.Candidate> filtered = TargetCandidates.filtered(candidates, false);
        check(filtered.equals(Arrays.asList(active, likely)), "filtered UI/CLI candidates");
        check(TargetCandidates.filtered(candidates, true).size() == 3, "show-all candidates");
        check("400".equals(TargetCandidates.resolveAutomatic(Arrays.asList(active))),
            "single automatic candidate");
        rejectsAutomatic(Collections.<TargetCandidates.Candidate>emptyList(), "matched no", "no candidate");
        rejectsAutomatic(filtered, "ambiguous", "multiple candidates");

        Map<String, String> commands = new LinkedHashMap<String, String>();
        commands.put("64720", "C:\\Java\\bin\\javaw.exe");
        check(JvmDiscovery.needsOperatingSystemFallback(commands),
            "executable-only ProcessHandle result requires OS fallback");
        commands.put("64720", "C:\\Java\\bin\\javaw.exe [parent=C:\\Games\\PrismLauncher.exe]");
        check(!JvmDiscovery.needsOperatingSystemFallback(commands),
            "recognized launcher parent avoids slow OS discovery");
        commands.put("64720", "C:\\Java\\bin\\javaw.exe [parent=C:\\Windows\\explorer.exe]");
        check(JvmDiscovery.needsOperatingSystemFallback(commands),
            "unrecognized parent still requests richer OS discovery");
        commands.put("64720", "C:\\Java\\bin\\javaw.exe org.prismlauncher.EntryPoint");
        check(!JvmDiscovery.needsOperatingSystemFallback(commands),
            "complete ProcessHandle command avoids OS fallback");
        Map<String, String> titled = new LinkedHashMap<String, String>();
        titled.put("64720", "javaw.exe");
        JvmDiscovery.appendWindowTitle(titled, "64720", "Minecraft 1.21.3");
        check(titled.get("64720").endsWith("[window=Minecraft 1.21.3]"),
            "Windows title is retained as fallback evidence");
        JvmDiscovery.appendWindowTitle(titled, "64720", "N/A");
        check(!titled.get("64720").contains("N/A"), "non-window tasklist marker is ignored");
        TargetCandidates.Candidate titledCandidate = new TargetCandidates.Candidate(
            "64720", titled.get("64720"), true, false);
        check("Minecraft 1.21.3".equals(titledCandidate.summary()),
            "compact instance summary prefers the window title");

        ReplArtifactAction.Installed old = new ReplArtifactAction.Installed(
            "Example", "installed", "client-main", "old-hash", 4L, true);
        ReplArtifactAction.Snapshot snapshot = new ReplArtifactAction.Snapshot(
            "running", Collections.singletonList(old));
        check(ReplArtifactAction.decide(snapshot, "Other", "new-hash")
                == ReplArtifactAction.Decision.INSTALL,
            "new dropped identity installs");
        check(ReplArtifactAction.decide(snapshot, "Example", "new-hash")
                == ReplArtifactAction.Decision.REPLACE,
            "changed dropped identity updates");
        check(ReplArtifactAction.decide(snapshot, "Example", "old-hash")
                == ReplArtifactAction.Decision.UNINSTALL,
            "identical dropped payload toggles off");

        File java = Files.createTempFile("mcrepl-ui-", ".java").toFile();
        File bundle = Files.createTempFile("mcrepl-ui-", ".mcrepl").toFile();
        File text = Files.createTempFile("mcrepl-ui-", ".txt").toFile();
        try {
            List<File> accepted = InjectorUi.acceptedArtifacts(
                Arrays.asList(text, bundle, java, new File("missing.java")));
            check(accepted.equals(Arrays.asList(bundle, java)),
                "drop target accepts existing Java and bundle files in order");
        } finally {
            java.delete();
            bundle.delete();
            text.delete();
        }
        System.out.println("PASS: shared UI/CLI JVM candidate discovery fixture");
    }

    private static void expect(boolean expected, String command) {
        boolean actual = TargetCandidates.isLikelyMinecraftCommand(command);
        if (actual != expected) {
            throw new AssertionError("classification=" + actual + " expected=" + expected + " command=" + command);
        }
    }

    private static TargetCandidates.Candidate candidate(
        String pid,
        boolean likely,
        boolean active) {
        return new TargetCandidates.Candidate(pid, "java fixture", likely, active);
    }

    private static void rejectsAutomatic(
        List<TargetCandidates.Candidate> candidates,
        String expected,
        String label) {
        boolean rejected = false;
        try {
            TargetCandidates.resolveAutomatic(candidates);
        } catch (IllegalArgumentException failure) {
            rejected = failure.getMessage().contains(expected);
        }
        check(rejected, label);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
