package dev.mcrepl.universal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.BaseStream;

/** Lists JVMs without making the UI depend on the optional JDK Attach API. */
final class JvmDiscovery {
    private static final long PROCESS_TIMEOUT_SECONDS = 15L;

    private JvmDiscovery() {}

    static List<Jvm> list() {
        Map<String, String> found = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> entry : Attacher.attachableJvms().entrySet()) {
            put(found, entry.getKey(), entry.getValue());
        }
        boolean processHandleWorked = discoverWithProcessHandle(found);
        if (!processHandleWorked || needsOperatingSystemFallback(found)) {
            discoverWithOperatingSystem(found);
        }
        List<Jvm> result = new ArrayList<Jvm>();
        for (Map.Entry<String, String> entry : found.entrySet()) {
            result.add(new Jvm(entry.getKey(), normalizeCommand(entry.getValue())));
        }
        return result;
    }

    static boolean needsOperatingSystemFallback(Map<String, String> found) {
        if (found.isEmpty()) return true;
        for (String command : found.values()) {
            String normalized = normalizeCommand(command);
            if ("(command unavailable)".equals(normalized)
                || isJavaExecutable(normalized)
                || (normalized.contains(" [parent=")
                    && !TargetCandidates.isLikelyMinecraftCommand(normalized))) {
                return true;
            }
        }
        return false;
    }

    private static boolean discoverWithProcessHandle(Map<String, String> found) {
        BaseStream<?, ?> stream = null;
        try {
            Class<?> handleClass = Class.forName("java.lang.ProcessHandle");
            Class<?> infoClass = Class.forName("java.lang.ProcessHandle$Info");
            stream = (BaseStream<?, ?>) handleClass.getMethod("allProcesses").invoke(null);
            Method pidMethod = handleClass.getMethod("pid");
            Method infoMethod = handleClass.getMethod("info");
            Method parentMethod = handleClass.getMethod("parent");
            Method commandMethod = infoClass.getMethod("command");
            Method commandLineMethod = infoClass.getMethod("commandLine");
            for (Object handle : iterable(stream)) {
                String pid = String.valueOf(pidMethod.invoke(handle));
                Object info = infoMethod.invoke(handle);
                String executable = optionalString(commandMethod.invoke(info));
                String commandLine = optionalString(commandLineMethod.invoke(info));
                if (isJavaExecutable(executable)) {
                    String discovered = commandLine;
                    if (discovered == null) {
                        discovered = executable;
                        String parent = parentExecutable(
                            handle, parentMethod, infoMethod, commandMethod);
                        if (parent != null) discovered += " [parent=" + parent + ']';
                    }
                    put(found, pid, discovered);
                }
            }
            return true;
        } catch (Throwable unavailableOnJava8OrDenied) {
            return false;
        } finally {
            if (stream != null) stream.close();
        }
    }

    private static String parentExecutable(
        Object handle,
        Method parentMethod,
        Method infoMethod,
        Method commandMethod) {
        try {
            Object rawParent = parentMethod.invoke(handle);
            if (!(rawParent instanceof Optional<?>)) return null;
            Optional<?> parent = (Optional<?>) rawParent;
            if (!parent.isPresent()) return null;
            Object parentInfo = infoMethod.invoke(parent.get());
            return optionalString(commandMethod.invoke(parentInfo));
        } catch (Throwable unavailable) {
            return null;
        }
    }

    private static Iterable<?> iterable(final BaseStream<?, ?> stream) {
        return new Iterable<Object>() {
            @Override
            @SuppressWarnings("unchecked")
            public java.util.Iterator<Object> iterator() {
                return (java.util.Iterator<Object>) stream.iterator();
            }
        };
    }

    private static String optionalString(Object value) {
        if (!(value instanceof Optional<?>)) return null;
        Optional<?> optional = (Optional<?>) value;
        return optional.isPresent() ? String.valueOf(optional.get()) : null;
    }

    private static void discoverWithOperatingSystem(Map<String, String> found) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (os.contains("win")) discoverWindows(found);
            else if (os.contains("linux")) discoverLinux(found);
            else if (os.contains("mac") || os.contains("darwin")) discoverPs(found);
        } catch (Exception ignored) {}
    }

    private static void discoverWindows(final Map<String, String> found) throws Exception {
        String script = "$ErrorActionPreference='Stop'; "
            + "Get-CimInstance Win32_Process -Filter \"Name='java.exe' OR Name='javaw.exe'\" | "
            + "ForEach-Object { $c=[string]$_.CommandLine; "
            + "'{0}:{1}' -f $_.ProcessId,[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($c)) }";
        String encoded = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
        LineConsumer records = new LineConsumer() {
            @Override
            public void accept(String line) {
                int separator = line.indexOf(':');
                if (separator <= 0) return;
                String pid = line.substring(0, separator).trim();
                try {
                    String command = new String(
                        Base64.getDecoder().decode(line.substring(separator + 1).trim()), StandardCharsets.UTF_8);
                    put(found, pid, command);
                } catch (IllegalArgumentException ignored) {}
            }
        };
        int exit;
        try {
            exit = readProcess(new String[] {
                "powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded
            }, records);
        } catch (Exception powershellUnavailableOrStuck) {
            exit = -1;
        }
        if (exit != 0 || needsOperatingSystemFallback(found)) {
            discoverWindowsTaskList(found, "java.exe");
            discoverWindowsTaskList(found, "javaw.exe");
        }
    }

    private static void discoverWindowsTaskList(final Map<String, String> found, final String executable)
        throws Exception {
        readProcess(new String[] {
            "tasklist.exe", "/V", "/FO", "CSV", "/NH", "/FI", "IMAGENAME eq " + executable
        },
            new LineConsumer() {
                @Override
                public void accept(String line) {
                    List<String> columns = parseCsv(line);
                    if (columns.size() >= 2 && columns.get(0).equalsIgnoreCase(executable)) {
                        put(found, columns.get(1), executable);
                        if (columns.size() >= 9) appendWindowTitle(found, columns.get(1), columns.get(8));
                    }
                }
            });
    }

    static void appendWindowTitle(Map<String, String> found, String pid, String title) {
        if (pid == null || !pid.matches("[0-9]+") || title == null) return;
        String normalized = title.trim();
        if (normalized.isEmpty() || "N/A".equalsIgnoreCase(normalized)) return;
        String suffix = " [window=" + normalized.replace('\r', ' ').replace('\n', ' ') + ']';
        String existing = found.get(pid);
        if (existing == null) found.put(pid, suffix.trim());
        else if (!existing.contains(suffix)) found.put(pid, normalizeCommand(existing) + suffix);
    }

    private static void discoverLinux(Map<String, String> found) throws IOException {
        Path proc = Paths.get("/proc");
        if (!Files.isDirectory(proc)) return;
        DirectoryStream<Path> directories = Files.newDirectoryStream(proc);
        try {
            for (Path directory : directories) {
                String pid = directory.getFileName().toString();
                if (!pid.matches("[0-9]+")) continue;
                try {
                    byte[] bytes = Files.readAllBytes(directory.resolve("cmdline"));
                    if (bytes.length == 0) continue;
                    int end = 0;
                    while (end < bytes.length && bytes[end] != 0) end++;
                    String executable = new String(bytes, 0, end, StandardCharsets.UTF_8);
                    if (!isJavaExecutable(executable)) continue;
                    for (int i = 0; i < bytes.length; i++) if (bytes[i] == 0) bytes[i] = ' ';
                    put(found, pid, new String(bytes, StandardCharsets.UTF_8).trim());
                } catch (IOException inaccessible) {}
            }
        } finally {
            directories.close();
        }
    }

    private static void discoverPs(final Map<String, String> found) throws Exception {
        readProcess(new String[] {"ps", "-axo", "pid=,command="}, new LineConsumer() {
            @Override
            public void accept(String line) {
                String trimmed = line.trim();
                int space = firstWhitespace(trimmed);
                if (space <= 0) return;
                String pid = trimmed.substring(0, space);
                String command = trimmed.substring(space).trim();
                if (isJavaExecutable(firstCommandToken(command))) put(found, pid, command);
            }
        });
    }

    /** Bounded, because a stuck WMI or ps query must not hang the CLI or the injector UI. */
    private static int readProcess(String[] command, final LineConsumer consumer) throws Exception {
        final Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        Thread collector = new Thread(new Runnable() {
            @Override
            public void run() {
                BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
                try {
                    String line;
                    while ((line = reader.readLine()) != null) consumer.accept(line);
                } catch (IOException ignored) {
                    // The process ended or was destroyed; its exit status decides the outcome.
                } finally {
                    try { reader.close(); } catch (IOException ignored) {}
                }
            }
        }, "mcrepl-jvm-discovery");
        collector.setDaemon(true);
        collector.start();
        if (!process.waitFor(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new TimeoutException(command[0] + " did not finish within " + PROCESS_TIMEOUT_SECONDS + " seconds");
        }
        collector.join(2_000L);
        return process.exitValue();
    }

    private static List<String> parseCsv(String line) {
        List<String> result = new ArrayList<String>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char character = line.charAt(i);
            if (character == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (character == ',' && !quoted) {
                result.add(field.toString());
                field.setLength(0);
            } else {
                field.append(character);
            }
        }
        result.add(field.toString());
        return result;
    }

    private static boolean isJavaExecutable(String command) {
        if (command == null || command.trim().isEmpty()) return false;
        // Split on both separators: process listings report Windows paths regardless of the host.
        String name = command.substring(Math.max(command.lastIndexOf('/'), command.lastIndexOf('\\')) + 1)
            .toLowerCase(Locale.ROOT);
        return name.equals("java") || name.equals("java.exe") || name.equals("javaw") || name.equals("javaw.exe");
    }

    private static String firstCommandToken(String command) {
        if (command.startsWith("\"")) {
            int quote = command.indexOf('"', 1);
            return quote < 0 ? command.substring(1) : command.substring(1, quote);
        }
        int whitespace = firstWhitespace(command);
        return whitespace < 0 ? command : command.substring(0, whitespace);
    }

    private static int firstWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) if (Character.isWhitespace(value.charAt(i))) return i;
        return -1;
    }

    private static void put(Map<String, String> found, String pid, String command) {
        if (pid == null || !pid.matches("[0-9]+")) return;
        String normalized = normalizeCommand(command);
        String existing = found.get(pid);
        if (existing == null || normalized.length() > normalizeCommand(existing).length()) found.put(pid, normalized);
    }

    private static String normalizeCommand(String command) {
        return command == null || command.trim().isEmpty() ? "(command unavailable)" : command.trim();
    }

    static final class Jvm {
        final String pid;
        final String command;

        Jvm(String pid, String command) {
            this.pid = pid;
            this.command = command;
        }
    }

    private interface LineConsumer {
        void accept(String line);
    }
}
