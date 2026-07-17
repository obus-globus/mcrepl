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

    private static final ProgressListener CONSOLE_PROGRESS = new ProgressListener() {
        @Override
        public void message(String message) {
            System.out.println(message);
        }
    };

    private Main() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length == 0) {
            launchUi();
            return;
        }
        if ("help".equals(arguments[0]) || "--help".equals(arguments[0])) {
            usage();
            return;
        }
        String command = arguments[0];
        if ("ui".equals(command) && arguments.length == 1) {
            launchUi();
        } else if ("inspect".equals(command)) {
            inspect();
        } else if ("attach".equals(command) && arguments.length == 2) {
            attach(arguments[1], CONSOLE_PROGRESS);
        } else if ("info".equals(command) && arguments.length == 2) {
            System.out.println(request(arguments[1], "GET", "/info", null));
        } else if ("exec".equals(command) && (arguments.length == 4 || arguments.length == 5)) {
            String method = arguments.length == 5 ? arguments[4] : "run";
            byte[] classBytes = Files.readAllBytes(new File(arguments[2]).toPath());
            String path = "/exec?class=" + encode(arguments[3]) + "&method=" + encode(method);
            System.out.println(executionRequest(arguments[1], path, classBytes));
        } else if ("exec-server".equals(command) && (arguments.length == 4 || arguments.length == 5)) {
            String method = arguments.length == 5 ? arguments[4] : "run";
            byte[] classBytes = Files.readAllBytes(new File(arguments[2]).toPath());
            String path = "/exec?class=" + encode(arguments[3]) + "&method=" + encode(method)
                + "&mode=server-main";
            System.out.println(executionRequest(arguments[1], path, classBytes));
        } else if ("exec-client".equals(command) && (arguments.length == 4 || arguments.length == 5)) {
            String method = arguments.length == 5 ? arguments[4] : "run";
            byte[] classBytes = Files.readAllBytes(new File(arguments[2]).toPath());
            String path = "/exec?class=" + encode(arguments[3]) + "&method=" + encode(method)
                + "&mode=client-main";
            System.out.println(executionRequest(arguments[1], path, classBytes));
        } else if ("run".equals(command) && arguments.length >= 3) {
            SourceCommand.run(java.util.Arrays.copyOfRange(arguments, 1, arguments.length), true);
        } else if ("prepare".equals(command) && arguments.length >= 3) {
            SourceCommand.run(java.util.Arrays.copyOfRange(arguments, 1, arguments.length), false);
        } else if ("mappings".equals(command) && arguments.length >= 2) {
            MappingCommand.run(java.util.Arrays.copyOfRange(arguments, 1, arguments.length));
        } else if ("stop".equals(command) && arguments.length == 2) {
            System.out.println(request(arguments[1], "POST", "/stop", new byte[0]));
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
        String token = randomToken();
        File discoveryFile = Discovery.file(pid).getCanonicalFile();
        Discovery.delete(discoveryFile);
        File jar = ownJar();
        final ProgressListener listener = progress;
        Attacher.Log log = new Attacher.Log() {
            @Override
            public void message(String message) {
                listener.message(message);
            }
        };
        Properties targetProperties = Attacher.systemProperties(pid, log);
        String encodedDiscovery = Base64.getUrlEncoder().withoutPadding().encodeToString(
            discoveryFile.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
        Attacher.loadAgent(pid, jar,
            "port=0,token=" + token + ",discovery64=" + encodedDiscovery, targetProperties, log);
        Properties discovery = awaitDiscovery(discoveryFile, pid, token, 10_000L);
        if (!token.equals(discovery.getProperty("token"))) {
            throw new IllegalStateException("discovery token differs from the attach token");
        }
        progress.message("attached pid=" + pid + " jar=" + jar.getCanonicalPath());
        progress.message("discovery=" + discoveryFile.getCanonicalPath());
        String info = request(pid, "GET", "/info", null);
        progress.message(info);
        return info;
    }

    static String request(String pid, String method, String path, byte[] body) throws Exception {
        return request(pid, method, path, body, "application/octet-stream");
    }

    static String request(
        String pid,
        String method,
        String path,
        byte[] body,
        String contentType) throws Exception {
        Properties discovery = awaitDiscovery(pid, 2_000L);
        int queryAt = path.indexOf('?');
        String requestPath = queryAt < 0 ? path : path.substring(0, queryAt);
        String requestQuery = queryAt < 0 ? null : path.substring(queryAt + 1);
        URL url = new java.net.URI(
            "http",
            null,
            discovery.getProperty("host"),
            Integer.parseInt(discovery.getProperty("port")),
            requestPath,
            requestQuery,
            null).toURL();
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(2_000);
        connection.setReadTimeout(10_000);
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
            archive ? SubmissionArchive.CONTENT_TYPE : "application/octet-stream");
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

    private static void usage() {
        System.out.println("mcREPL");
        System.out.println("  java -jar mcrepl.jar                 # graphical injector");
        System.out.println("  java -jar mcrepl.jar ui");
        System.out.println("  java -jar mcrepl.jar inspect");
        System.out.println("  java -jar mcrepl.jar attach <pid>");
        System.out.println("  java -jar mcrepl.jar info <pid>");
        System.out.println("  java -jar mcrepl.jar exec <pid> <class-or-archive> <binary-name> [method]");
        System.out.println("  java -jar mcrepl.jar exec-server <pid> <class-or-archive> <binary-name> [method]");
        System.out.println("  java -jar mcrepl.jar exec-client <pid> <class-or-archive> <binary-name> [method]");
        System.out.println("  java -jar mcrepl.jar run <pid> <source.java> [--source-namespace=runtime|mojmap|yarn] [options]");
        System.out.println("  java -jar mcrepl.jar prepare <pid> <source.java> --out=<classes.jar> [options]");
        System.out.println("  java -jar mcrepl.jar mappings status [--minecraft=<version>] [--loader=<loader>] [options]");
        System.out.println("  java -jar mcrepl.jar stop <pid>");
    }
}
