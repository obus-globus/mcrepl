package dev.mcrepl.universal;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/** Plain-JRE attach through vendored apangin/jattach 2.2 binaries. */
final class Jattach {
    private static final String RESOURCE_ROOT = "/META-INF/mcrepl/jattach/";
    private static final Pattern AGENT_RETURN = Pattern.compile("(?:return code:\\s*)?(-?\\d+)",
        Pattern.CASE_INSENSITIVE);
    /** Windows jattach copies each attach argument into a MAX_PATH buffer, silently truncating. */
    private static final int WINDOWS_MAX_ARGUMENT = 259;
    private static final Map<String, String> SHA256;
    private static volatile File cachedBinary;

    static {
        Map<String, String> hashes = new LinkedHashMap<String, String>();
        hashes.put("jattach-linux-x64", "a08cb795a1e8d11ea6c2dd6adf8c9edead9a7c3bbca07681dad79cc3eaec0ef4");
        hashes.put("jattach-linux-arm64", "a2b015914a1e7db4387884d68e5970e2473aea26e3309153644ce2d66a046293");
        hashes.put("jattach-macos", "e0a397ab291954d4aa1b980a3ffa78a6792c59bb1bd3b7ed43a55966801bfdd9");
        hashes.put("jattach-windows-x64.exe", "0a2358700b1294fdd7f3db23b28e4d9e5577025d694c3abf851bed9d73c9c1b1");
        SHA256 = Collections.unmodifiableMap(hashes);
    }

    private Jattach() {}

    static boolean isSupportedPlatform() {
        return resourceFor(System.getProperty("os.name", ""), System.getProperty("os.arch", "")) != null;
    }

    static void loadAgent(
        String pid,
        File agentJar,
        String agentArguments,
        Attacher.Log log)
        throws Exception {
        File binary = extractBinary();
        String option = agentJar.getCanonicalPath() + "=" + agentArguments;
        if (binary.getName().endsWith(".exe") && option.length() > WINDOWS_MAX_ARGUMENT) {
            throw new IllegalStateException("native attach on Windows truncates the agent option string at "
                + WINDOWS_MAX_ARGUMENT + " characters, but it needs " + option.length()
                + "; run the injector on a JDK (jdk.attach) or from a shorter JAR path");
        }
        final int[] agentReturn = {Integer.MIN_VALUE};
        final boolean[] responseSeen = {false};
        int exit = run(new String[] {
            binary.getAbsolutePath(), pid, "load", "instrument", "false", option
        }, new LineConsumer() {
            @Override
            public void accept(String line) {
                log.message(line);
                if (responseSeen[0] && agentReturn[0] == Integer.MIN_VALUE) {
                    Matcher match = AGENT_RETURN.matcher(line.trim());
                    if (match.matches()) agentReturn[0] = Integer.parseInt(match.group(1));
                }
                if (line.startsWith("JVM response code")) responseSeen[0] = true;
            }
        });
        if (exit != 0) throw new IllegalStateException("jattach exited with code " + exit);
        // POSIX jattach exits with the agent's return code, but Windows jattach exits with the
        // command status only. The line after the response code carries the agent's result:
        // "return code: N" from Java 9+ targets, a bare number from Java 8 targets.
        if (agentReturn[0] != Integer.MIN_VALUE && agentReturn[0] != 0) {
            throw new IllegalStateException("agentmain returned " + agentReturn[0]);
        }
    }

    static String resourceFor(String osName, String architecture) {
        String os = osName.toLowerCase(Locale.ROOT);
        String arch = architecture.toLowerCase(Locale.ROOT);
        boolean x64 = arch.equals("amd64") || arch.equals("x86_64") || arch.equals("x64");
        boolean arm64 = arch.equals("aarch64") || arch.equals("arm64");
        if (os.contains("win")) return x64 ? "jattach-windows-x64.exe" : null;
        if (os.contains("mac") || os.contains("darwin")) return x64 || arm64 ? "jattach-macos" : null;
        if (os.contains("linux")) {
            if (x64) return "jattach-linux-x64";
            if (arm64) return "jattach-linux-arm64";
        }
        return null;
    }

    static void verifyBundledResources() throws IOException {
        for (Map.Entry<String, String> entry : SHA256.entrySet()) {
            InputStream input = Jattach.class.getResourceAsStream(RESOURCE_ROOT + entry.getKey());
            if (input == null) throw new FileNotFoundException("missing " + RESOURCE_ROOT + entry.getKey());
            try {
                String actual = sha256(readAll(input));
                if (!entry.getValue().equals(actual)) {
                    throw new IOException(entry.getKey() + " SHA-256 is " + actual + ", expected " + entry.getValue());
                }
            } finally {
                input.close();
            }
        }
    }

    private static synchronized File extractBinary() throws IOException {
        if (cachedBinary != null && cachedBinary.isFile()) return cachedBinary;
        String resource = resourceFor(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
        if (resource == null) {
            throw new IOException("no bundled jattach binary for " + System.getProperty("os.name")
                + " / " + System.getProperty("os.arch"));
        }
        String configuredDirectory = System.getProperty("mcrepl.jattach.dir");
        Path directory;
        if (configuredDirectory == null || configuredDirectory.trim().isEmpty()) {
            directory = Files.createTempDirectory("mcrepl-jattach-");
        } else {
            Path base = new File(configuredDirectory).toPath();
            Files.createDirectories(base);
            directory = Files.createTempDirectory(base, "mcrepl-jattach-");
        }
        directory.toFile().deleteOnExit();
        Path output = directory.resolve(resource.endsWith(".exe") ? "jattach.exe" : "jattach");
        InputStream input = Jattach.class.getResourceAsStream(RESOURCE_ROOT + resource);
        if (input == null) throw new FileNotFoundException("missing bundled binary " + RESOURCE_ROOT + resource);
        try {
            Files.copy(input, output, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            input.close();
        }
        verifySha256(output, SHA256.get(resource), resource);
        File executable = output.toFile();
        executable.deleteOnExit();
        if (!executable.setExecutable(true, true) && !executable.canExecute()) {
            throw new IOException("could not make extracted jattach executable: " + executable);
        }
        cachedBinary = executable;
        return executable;
    }

    private static void verifySha256(Path file, String expected, String resource) throws IOException {
        String actual = sha256(Files.readAllBytes(file));
        if (!expected.equals(actual)) {
            throw new IOException("bundled " + resource + " SHA-256 is " + actual + ", expected " + expected);
        }
    }

    private static String sha256(byte[] content) throws IOException {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content);
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte value : digest) result.append(String.format("%02x", value & 0xff));
            return result.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException("SHA-256 is unavailable", impossible);
        }
    }

    private static int run(String[] command, LineConsumer output) throws Exception {
        final Process process = new ProcessBuilder(Arrays.asList(command)).redirectErrorStream(true).start();
        final BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
        final AtomicReference<Throwable> readFailure = new AtomicReference<Throwable>();
        Thread collector = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String line;
                    while ((line = reader.readLine()) != null) output.accept(line);
                } catch (Throwable failure) {
                    readFailure.set(failure);
                } finally {
                    try { reader.close(); } catch (IOException ignored) {}
                }
            }
        }, "mcrepl-jattach-output");
        collector.setDaemon(true);
        collector.start();
        if (!process.waitFor(30L, TimeUnit.SECONDS)) {
            process.destroy();
            if (!process.waitFor(2L, TimeUnit.SECONDS)) process.destroyForcibly();
            collector.join(2_000L);
            throw new TimeoutException("jattach did not finish within 30 seconds");
        }
        collector.join(2_000L);
        Throwable failure = readFailure.get();
        if (failure != null) {
            if (failure instanceof Exception) throw (Exception) failure;
            if (failure instanceof Error) throw (Error) failure;
            throw new IllegalStateException("cannot read jattach output", failure);
        }
        return process.exitValue();
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
        return output.toByteArray();
    }

    private interface LineConsumer {
        void accept(String line);
    }
}
