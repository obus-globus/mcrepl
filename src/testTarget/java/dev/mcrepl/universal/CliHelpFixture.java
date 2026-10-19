package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Plain-JVM regression for complete, command-addressable CLI help. */
public final class CliHelpFixture {
    private CliHelpFixture() {}

    public static void main(String[] arguments) throws Exception {
        String global = capture("--help");
        check(global.contains("help <command>"), "global command-help discovery");
        check(global.contains("mappings status"), "global mappings command");
        check(global.contains("candidates"), "global candidate command");

        String candidates = capture("candidates", "--help");
        check(candidates.equals(capture("help", "candidates")), "candidate help aliases");
        check(candidates.contains("candidates [--all]"), "candidate show-all option");
        check(candidates.contains("PID argument of '+'"), "candidate automatic-selection contract");

        String run = capture("run", "--help");
        check(run.equals(capture("help", "run")), "run help aliases");
        check(run.contains("--source-namespace=runtime|mojmap|yarn|mcp"),
            "all source namespaces");
        check(run.contains("--mode=async|client-main|server-main"), "execution modes");
        check(!run.contains("--method=<name>"), "managed run has no arbitrary method option");
        check(run.contains("--replace"), "explicit replacement option");
        check(run.contains("run(java.util.Map<String, Object> context)"),
            "managed run context signature");
        check(run.indexOf("Java source options") > run.indexOf("--replace")
                && run.indexOf("Java source options") < run.indexOf("--source-namespace="),
            "source-only options are labeled apart from bundle options");

        String toggle = capture("toggle", "--help");
        check(toggle.equals(capture("help", "toggle")), "toggle help aliases");
        check(toggle.contains("toggle <pid|+> <source.java|bundle.mcrepl>"),
            "toggle accepts both authoring forms");
        check(toggle.contains("install it when absent"), "toggle lifecycle contract");
        check(toggle.contains("--mode=async|client-main|server-main"),
            "toggle installation mode");
        check(!toggle.contains("--replace"), "toggle does not conflate replacement");

        String prepare = capture("prepare", "-h");
        check(prepare.contains("--out=<submission.zip>"), "prepare output");
        check(prepare.contains("--offline"), "prepare offline option");

        String checkHelp = capture("check", "--help");
        check(checkHelp.equals(capture("help", "check")), "universal check help aliases");
        check(checkHelp.contains("every declared stable target"), "universal check scope");
        check(checkHelp.contains("runtime is attached-only"), "universal mapping boundary");
        String build = capture("build", "--help");
        check(build.equals(capture("help", "build")), "universal build help aliases");
        check(build.contains("default: source path with .mcrepl extension"), "bundle output default");

        String exec = capture("help", "exec-server");
        check(exec.equals(capture("exec-server", "--help")), "exec help aliases");
        check(exec.contains("[method]"), "positional method");
        check(exec.contains("default: run"), "method default");
        check(exec.contains("<pid|+>"), "automatic PID syntax");
        check(exec.contains("non-static method requires an accessible no-argument constructor"),
            "instance method contract");
        check(exec.contains("instrumentation, mixins,"), "context lists the mixins service");

        String installed = capture("installed", "--help");
        check(installed.contains("installed <pid|+>"), "installed-list command");
        String uninstall = capture("uninstall", "--help");
        check(uninstall.contains(
            "uninstall <pid|+> <entry-class|source.java|bundle.mcrepl>"),
            "symmetric uninstall command");
        check(uninstall.contains("same entry-class identity used by run"),
            "uninstall artifact resolution");

        String mappings = capture("mappings", "status", "--help");
        check(mappings.equals(capture("help", "mappings", "status")),
            "mappings help aliases");
        check(mappings.equals(capture("mappings", "--help")), "mappings short help form");
        check(mappings.contains("vanilla|fabric|legacy-fabric|forge|neoforge"), "loader values");
        check(mappings.contains("--refresh"), "mapping refresh option");
        rejects(new String[] {"prepare", "0", "missing.java", "--mode=async"},
            "--mode applies to run", "prepare rejects run-only option");
        rejects(new String[] {"run", "0", "missing.java", "--out=classes.jar"},
            "--out applies to prepare", "run rejects prepare-only option");
        rejects(new String[] {"toggle", "0", "missing.java"},
            "source not found", "toggle validates source before target lookup");
        rejects(new String[] {"toggle", "0", "missing.mcrepl"},
            "universal bundle not found", "toggle validates bundle before target lookup");
        rejects(new String[] {"toggle", "0", "missing.java", "--replace"},
            "--replace applies to run, not toggle", "toggle rejects replacement option");
        rejects(new String[] {"uninstall", "0", "missing.java"},
            "source not found", "uninstall reports missing source as a path");
        rejects(new String[] {"uninstall", "0", "missing.mcrepl"},
            "universal bundle not found", "uninstall reports missing bundle as a path");

        Path sourceDirectory = Files.createTempDirectory("mcrepl-lifecycle-help-");
        Path source = sourceDirectory.resolve("Example.java");
        try {
            Files.write(source, (
                "package fixture.lifecycle;\n"
                    + "public final class Example {}\n").getBytes(StandardCharsets.UTF_8));
            check("fixture.lifecycle.Example".equals(
                LifecycleCommand.identity(source.toString(), null)),
                "uninstall infers source entry identity without compilation");
            check("fixture.Override".equals(
                LifecycleCommand.identity(source.toString(), "fixture.Override")),
                "uninstall honors the same explicit source entry identity");
            check("fixture.lifecycle.Example".equals(
                LifecycleCommand.identity("fixture.lifecycle.Example", null)),
                "uninstall retains direct identity compatibility");
        } finally {
            Files.deleteIfExists(source);
            Files.deleteIfExists(sourceDirectory);
        }
        Path sidecar = Files.createDirectory(java.nio.file.Paths.get("LifecycleSidecarFixture"));
        try {
            check("LifecycleSidecarFixture".equals(
                LifecycleCommand.identity("LifecycleSidecarFixture", null)),
                "bare identity is not mistaken for a same-named sidecar directory");
        } finally {
            Files.deleteIfExists(sidecar);
        }
        System.out.println("PASS: command-specific CLI help");
    }

    private static String capture(String... arguments) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream output = new PrintStream(bytes, true, "UTF-8");
        try {
            System.setOut(output);
            Main.main(arguments);
        } finally {
            System.setOut(original);
            output.close();
        }
        return bytes.toString("UTF-8").replace("\r\n", "\n");
    }

    private static void rejects(String[] arguments, String message, String label) throws Exception {
        boolean rejected = false;
        try {
            Main.main(arguments);
        } catch (IllegalArgumentException expected) {
            rejected = expected.getMessage().contains(message);
        }
        check(rejected, label);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
