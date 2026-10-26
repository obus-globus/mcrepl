package dev.mcrepl.universal;

import java.awt.GraphicsEnvironment;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Map;
import java.util.Properties;
import java.util.Base64;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/** Executable side of the exact same mod/agent JAR. */
public final class Main {
    interface ProgressListener {
        void message(String message);
    }

    static final ProgressListener CONSOLE_PROGRESS = new ProgressListener() {
        @Override
        public void message(String message) {
            System.out.println(message);
        }
    };

    private static final long MAX_AGENT_JAR_BYTES = 64L * 1024 * 1024;

    private Main() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length == 0) {
            launchUi();
            return;
        }
        if (isHelp(arguments[0])) {
            if (arguments.length == 1) {
                usage();
                return;
            }
            if ((arguments.length == 2 && commandUsage(arguments[1]))
                || (arguments.length == 3 && "mappings".equals(arguments[1])
                    && "status".equals(arguments[2]) && commandUsage("mappings"))) {
                return;
            }
            usage();
            System.exit(2);
        }
        if ((arguments.length == 2 && isHelp(arguments[1]) && commandUsage(arguments[0]))
            || (arguments.length == 3 && "mappings".equals(arguments[0])
                && "status".equals(arguments[1]) && isHelp(arguments[2])
                && commandUsage("mappings"))) {
            return;
        }
        String command = arguments[0];
        if ("ui".equals(command) && arguments.length == 1) {
            launchUi();
        } else if ("candidates".equals(command)) {
            TargetCandidates.run(java.util.Arrays.copyOfRange(arguments, 1, arguments.length));
        } else if ("inspect".equals(command)) {
            inspect();
        } else if ("attach".equals(command) && arguments.length == 2) {
            attach(TargetCandidates.resolvePid(arguments[1]), CONSOLE_PROGRESS);
        } else if ("info".equals(command) && arguments.length == 2) {
            System.out.println(request(TargetCandidates.resolveActivePid(arguments[1]), "GET", "/info", null));
        } else if ("installed".equals(command) && arguments.length == 2) {
            LifecycleCommand.installed(arguments[1]);
        } else if ("uninstall".equals(command) && arguments.length >= 3) {
            LifecycleCommand.uninstall(
                java.util.Arrays.copyOfRange(arguments, 1, arguments.length));
        } else if ("toggle".equals(command) && arguments.length >= 3) {
            LifecycleCommand.toggle(
                java.util.Arrays.copyOfRange(arguments, 1, arguments.length));
        } else if ("exec".equals(command) && (arguments.length == 4 || arguments.length == 5)) {
            String method = arguments.length == 5 ? arguments[4] : "run";
            byte[] classBytes = Files.readAllBytes(new File(arguments[2]).toPath());
            String path = "/exec?class=" + encode(arguments[3]) + "&method=" + encode(method);
            System.out.println(executionRequest(
                TargetCandidates.resolveActivePid(arguments[1]), path, classBytes));
        } else if ("exec-server".equals(command) && (arguments.length == 4 || arguments.length == 5)) {
            String method = arguments.length == 5 ? arguments[4] : "run";
            byte[] classBytes = Files.readAllBytes(new File(arguments[2]).toPath());
            String path = "/exec?class=" + encode(arguments[3]) + "&method=" + encode(method)
                + "&mode=server-main";
            System.out.println(executionRequest(
                TargetCandidates.resolveActivePid(arguments[1]), path, classBytes));
        } else if ("exec-client".equals(command) && (arguments.length == 4 || arguments.length == 5)) {
            String method = arguments.length == 5 ? arguments[4] : "run";
            byte[] classBytes = Files.readAllBytes(new File(arguments[2]).toPath());
            String path = "/exec?class=" + encode(arguments[3]) + "&method=" + encode(method)
                + "&mode=client-main";
            System.out.println(executionRequest(
                TargetCandidates.resolveActivePid(arguments[1]), path, classBytes));
        } else if ("run".equals(command) && arguments.length >= 3) {
            String[] runArguments = java.util.Arrays.copyOfRange(arguments, 1, arguments.length);
            if (runArguments[1].toLowerCase(java.util.Locale.ROOT).endsWith(".mcrepl")) {
                BundleCommand.run(runArguments);
            } else {
                SourceCommand.run(runArguments, true);
            }
        } else if ("prepare".equals(command) && arguments.length >= 3) {
            SourceCommand.run(java.util.Arrays.copyOfRange(arguments, 1, arguments.length), false);
        } else if ("check".equals(command) && arguments.length >= 2) {
            UniversalCommand.run(java.util.Arrays.copyOfRange(arguments, 1, arguments.length), false);
        } else if ("build".equals(command) && arguments.length >= 2) {
            UniversalCommand.run(java.util.Arrays.copyOfRange(arguments, 1, arguments.length), true);
        } else if ("mappings".equals(command) && arguments.length >= 2) {
            MappingCommand.run(java.util.Arrays.copyOfRange(arguments, 1, arguments.length));
        } else if ("stop".equals(command) && arguments.length == 2) {
            System.out.println(lifecycleRequest(
                TargetCandidates.resolveActivePid(arguments[1]), "/stop"));
        } else {
            usage();
            System.exit(2);
        }
    }

    private static void inspect() throws Exception {
        File jar = ownJar();
        Manifest manifest;
        JarFile jarFile = new JarFile(jar);
        try {
            manifest = jarFile.getManifest();
        } finally {
            jarFile.close();
        }
        Attributes attributes = manifest.getMainAttributes();
        System.out.println("jar=" + jar.getCanonicalPath());
        System.out.println("version=" + attributes.getValue("Implementation-Version"));
        System.out.println("main=" + attributes.getValue("Main-Class"));
        System.out.println("premain=" + attributes.getValue("Premain-Class"));
        System.out.println("agent=" + attributes.getValue("Agent-Class"));
        System.out.println("java=" + System.getProperty("java.version"));
    }

    private static void launchUi() throws Exception {
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("A graphical desktop is unavailable; use an explicit CLI command.");
            usage();
            return;
        }
        InjectorUi.open();
    }

    static String attach(String pid, ProgressListener progress) throws Exception {
        long started = System.nanoTime();
        String token = randomToken();
        File discoveryFile = Discovery.file(pid).getCanonicalFile();
        byte[] previousDiscovery = discoveryFile.isFile()
            ? Files.readAllBytes(discoveryFile.toPath()) : null;
        Discovery.delete(discoveryFile);
        File source = ownJar();
        File jar = immutableAgentCopy(source);
        final ProgressListener listener = progress;
        Attacher.Log log = new Attacher.Log() {
            @Override
            public void message(String message) {
                listener.message(message);
            }
        };
        String encodedDiscovery = Base64.getUrlEncoder().withoutPadding().encodeToString(
            discoveryFile.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
        try {
            Attacher.loadAgent(pid, jar,
                "port=0,token=" + token + ",discovery64=" + encodedDiscovery, log);
        } catch (Exception attachFailure) {
            if (previousDiscovery != null && !discoveryFile.exists()) {
                Files.write(discoveryFile.toPath(), previousDiscovery);
            }
            throw attachFailure;
        }
        long agentLoaded = System.nanoTime();
        Properties discovery = awaitDiscovery(discoveryFile, pid, token, 10_000L);
        long discovered = System.nanoTime();
        if (!token.equals(discovery.getProperty("token"))) {
            throw new IllegalStateException("discovery token differs from the attach token");
        }
        progress.message("attached pid=" + pid + " jar=" + source.getCanonicalPath()
            + " copy=" + jar.getCanonicalPath());
        progress.message("discovery=" + discoveryFile.getCanonicalPath());
        String info = request(pid, "GET", "/target", null);
        long inspected = System.nanoTime();
        progress.message("attach timing loadAgentMs=" + elapsedMillis(started, agentLoaded)
            + " discoveryMs=" + elapsedMillis(agentLoaded, discovered)
            + " targetMs=" + elapsedMillis(discovered, inspected)
            + " totalMs=" + elapsedMillis(started, inspected));
        progress.message(info);
        return info;
    }

    static String request(String pid, String method, String path, byte[] body) throws Exception {
        return request(pid, method, path, body, "application/octet-stream");
    }

    static boolean ping(String pid) {
        // request() waits up to two seconds for a discovery record to appear; a JVM without one
        // is simply not attached, which the UI polls for on a timer.
        if (!Discovery.exists(pid)) return false;
        try {
            Map<String, Object> response = Json.decodeObject(request(
                pid, "GET", "/ping", null, "application/octet-stream", 250));
            return Boolean.TRUE.equals(response.get("ok")) && pid.equals(String.valueOf(response.get("pid")));
        } catch (Exception unavailable) {
            return false;
        }
    }

    static String request(
        String pid,
        String method,
        String path,
        byte[] body,
        String contentType) throws Exception {
        return request(pid, method, path, body, contentType, 10_000);
    }

    private static String request(
        String pid,
        String method,
        String path,
        byte[] body,
        String contentType,
        int readTimeoutMillis) throws Exception {
        Properties discovery = awaitDiscovery(pid, 2_000L);
        int queryAt = path.indexOf('?');
        String requestPath = queryAt < 0 ? path : path.substring(0, queryAt);
        String requestQuery = queryAt < 0 ? null : path.substring(queryAt + 1);
        // Query values are already form-encoded by callers. Do not quote '%' again.
        String base = new java.net.URI(
            "http",
            null,
            discovery.getProperty("host"),
            Integer.parseInt(discovery.getProperty("port")),
            requestPath,
            null,
            null).toASCIIString();
        URL url = new java.net.URI(base + (requestQuery == null ? "" : "?" + requestQuery)).toURL();
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(2_000);
        connection.setReadTimeout(readTimeoutMillis);
        connection.setRequestMethod(method);
        connection.setRequestProperty("X-MCRepl-Token", discovery.getProperty("token"));
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", contentType);
            connection.setFixedLengthStreamingMode(body.length);
            connection.getOutputStream().write(body);
        }
        int status = connection.getResponseCode();
        InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String response = new String(readAll(input), StandardCharsets.UTF_8);
        if (status >= 400) throw new IOException("HTTP " + status + ": " + response);
        return response;
    }

    private static String executionRequest(String pid, String path, byte[] bytes) throws Exception {
        boolean archive = bytes.length >= 4
            && bytes[0] == 0x50 && bytes[1] == 0x4b && bytes[2] == 0x03 && bytes[3] == 0x04;
        return request(
            pid,
            "POST",
            path,
            bytes,
            archive ? SubmissionArchive.CONTENT_TYPE : "application/octet-stream",
            0);
    }

    /**
     * Posts a submission archive without a read timeout: the target answers with the result or
     * its own synchronized-execution deadline, which can exceed the status-request timeout.
     */
    static String submitArchive(String pid, String path, byte[] archive) throws Exception {
        return request(pid, "POST", path, archive, SubmissionArchive.CONTENT_TYPE, 0);
    }

    static String lifecycleRequest(String pid, String path) throws Exception {
        return request(pid, "POST", path, new byte[0], "application/octet-stream", 0);
    }

    private static Properties awaitDiscovery(String pid, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        IOException lastFailure = null;
        while (System.currentTimeMillis() < deadline) {
            if (Discovery.exists(pid)) {
                try {
                    Properties values = Discovery.read(pid);
                    if (pid.equals(values.getProperty("pid"))) return values;
                } catch (IOException incompleteWrite) {
                    lastFailure = incompleteWrite;
                }
            }
            Thread.sleep(50L);
        }
        throw new IOException("timed out waiting for discovery file " + Discovery.file(pid), lastFailure);
    }

    private static Properties awaitDiscovery(
        File file,
        String pid,
        String expectedToken,
        long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        IOException lastFailure = null;
        while (System.currentTimeMillis() < deadline) {
            if (Discovery.exists(file)) {
                try {
                    Properties values = Discovery.read(file);
                    if (pid.equals(values.getProperty("pid"))
                        && expectedToken.equals(values.getProperty("token"))) return values;
                } catch (IOException incompleteWrite) {
                    lastFailure = incompleteWrite;
                }
            }
            Thread.sleep(50L);
        }
        throw new IOException("timed out waiting for authenticated discovery file " + file, lastFailure);
    }

    private static File ownJar() throws Exception {
        File location = new File(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (!location.isFile() || !location.getName().endsWith(".jar")) {
            throw new IllegalStateException("run this command from the built universal JAR, not " + location);
        }
        return location;
    }

    /**
     * The target JVM reads an attached JAR lazily for as long as it runs, so a core attached
     * straight from mcrepl.jar breaks once that file is rebuilt or replaced in place. It attaches
     * an immutable content-addressed copy in the per-user cache instead.
     */
    private static File immutableAgentCopy(File jar) throws Exception {
        InputStream input = Files.newInputStream(jar.toPath());
        try {
            return new ArtifactCache(ArtifactCache.defaultRoot()).importStream(input, MAX_AGENT_JAR_BYTES);
        } finally {
            input.close();
        }
    }

    private static byte[] readAll(InputStream input) throws IOException {
        if (input == null) return new byte[0];
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
        return output.toByteArray();
    }

    static String encode(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static long elapsedMillis(long start, long end) {
        return Math.round((end - start) / 1_000_000.0d);
    }

    private static boolean isHelp(String argument) {
        return "help".equals(argument) || "--help".equals(argument) || "-h".equals(argument);
    }

    private static boolean commandUsage(String command) {
        if ("run".equals(command)) {
            SourceCommand.usage(true);
        } else if ("toggle".equals(command)) {
            SourceCommand.usage("toggle");
        } else if ("prepare".equals(command)) {
            SourceCommand.usage(false);
        } else if ("mappings".equals(command)) {
            MappingCommand.usage();
        } else if ("check".equals(command)) {
            UniversalCommand.usage(false);
        } else if ("build".equals(command)) {
            UniversalCommand.usage(true);
        } else if ("exec".equals(command) || "exec-server".equals(command)
            || "exec-client".equals(command)) {
            executionUsage(command);
        } else if ("ui".equals(command)) {
            simpleUsage("ui", "Open the graphical running-JVM picker and injector.");
        } else if ("candidates".equals(command)) {
            TargetCandidates.usage();
        } else if ("inspect".equals(command)) {
            simpleUsage("inspect", "Print this JAR's path, version, entry points, and Java runtime.");
        } else if ("attach".equals(command)) {
            simpleUsage("attach <pid|+>", "Attach this JAR to a running JVM and start or upgrade mcREPL.");
        } else if ("info".equals(command)) {
            simpleUsage("info <pid|+>", "Print authenticated target, loader, hook, and endpoint state as JSON.");
        } else if ("installed".equals(command)) {
            simpleUsage("installed <pid|+>", "List resident REPL installations as JSON.");
        } else if ("uninstall".equals(command)) {
            uninstallUsage();
        } else if ("stop".equals(command)) {
            simpleUsage("stop <pid|+>",
                "Uninstall resident REPLs, verify hook restoration, and stop mcREPL.");
        } else {
            return false;
        }
        return true;
    }

    private static void simpleUsage(String syntax, String description) {
        System.out.println("Usage: java -jar mcrepl.jar " + syntax);
        System.out.println();
        System.out.println(description);
    }

    private static void uninstallUsage() {
        System.out.println(
            "Usage: java -jar mcrepl.jar uninstall <pid|+>"
                + " <entry-class|source.java|bundle.mcrepl> [--class=<binary-name>]");
        System.out.println();
        System.out.println("Remove one resident REPL and run its optional cleanup.");
        System.out.println("Source and bundle paths are resolved to the same entry-class identity used by run.");
    }

    private static void executionUsage(String command) {
        String mode = "exec".equals(command) ? "asynchronously"
            : ("exec-server".equals(command) ? "on the server main thread"
                : "on the client main thread");
        System.out.println("Usage: java -jar mcrepl.jar " + command
            + " <pid|+> <class-or-archive> <binary-name> [method]");
        System.out.println();
        System.out.println("Execute a compiled submission " + mode + ".");
        System.out.println();
        System.out.println("Arguments:");
        System.out.println("  <pid|+>             Process id, or + when exactly one Minecraft candidate exists.");
        System.out.println("  <class-or-archive>  A .class file or mcREPL submission archive.");
        System.out.println("  <binary-name>       Fully qualified entry class, for example demo.Example.");
        System.out.println("  [method]            Entry method name; default: run.");
        entryMethodUsage();
    }

    static void entryMethodUsage() {
        System.out.println();
        System.out.println("Entry method:");
        System.out.println("  <method>()");
        System.out.println("  <method>(java.util.Map<String, Object> context)");
        System.out.println("  The method may be static. A non-static method requires an accessible no-argument constructor.");
        System.out.println(
            "  Context keys include instrumentation, mixins, activationModes, runtime, and executionMode.");
        System.out.println("  The returned value is reported as String.valueOf(result).");
        System.out.println("  Persistent REPLs may declare static uninstall(java.util.Map) cleanup.");
    }

    private static void usage() {
        System.out.println("mcREPL");
        System.out.println("Usage: java -jar mcrepl.jar <command> [arguments]");
        System.out.println("       java -jar mcrepl.jar              # graphical injector");
        System.out.println();
        System.out.println("Commands:");
        System.out.println("  ui                 Open the graphical injector.");
        System.out.println("  candidates         List likely running Minecraft JVMs; pass --all for every JVM.");
        System.out.println("  inspect            Inspect this universal JAR.");
        System.out.println("  attach <pid|+>     Attach or upgrade mcREPL in a running JVM.");
        System.out.println("  info <pid|+>       Print target and service information.");
        System.out.println("  installed <pid|+>  List resident REPL installations.");
        System.out.println("  uninstall ...      Turn off a resident REPL by identity, source, or bundle.");
        System.out.println("  toggle ...         Turn a source or bundle REPL off when present, on when absent.");
        System.out.println("  exec ...           Execute compiled bytecode asynchronously.");
        System.out.println("  exec-server ...    Execute compiled bytecode on the server main thread.");
        System.out.println("  exec-client ...    Execute compiled bytecode on the client main thread.");
        System.out.println("  run ...            Execute Java source or a precompiled universal bundle.");
        System.out.println("  prepare ...        Compile and optionally remap Java source to an archive.");
        System.out.println("  check ...          Check universal Java source against every declared stable target.");
        System.out.println("  build ...          Build universal Java source into a precompiled .mcrepl bundle.");
        System.out.println("  mappings status    Inspect available mapping providers.");
        System.out.println("  stop <pid|+>       Uninstall resident REPLs and stop mcREPL.");
        System.out.println();
        System.out.println("Run 'java -jar mcrepl.jar help <command>' or '<command> --help' for details.");
    }

}
