package dev.mcrepl.universal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Callable;

final class HttpExecutionService {
    private static final int MAX_CLASS_BYTES = 2 * 1024 * 1024;

    private final Control control;
    private final AgentOptions options;
    private final String token;
    private HttpServer server;
    private ExecutorService executor;

    HttpExecutionService(Control control, AgentOptions options) {
        this.control = control;
        this.options = options;
        this.token = options.token == null || options.token.isEmpty() ? randomToken() : options.token;
    }

    synchronized void start() throws IOException {
        if (server != null) return;
        HttpServer created = HttpServer.create(new InetSocketAddress("127.0.0.1", options.port), 0);
        executor = Executors.newFixedThreadPool(2, new DaemonThreadFactory());
        created.setExecutor(executor);
        created.createContext("/info", new InfoHandler());
        created.createContext("/exec", new ExecHandler());
        created.createContext("/stop", new StopHandler());
        created.start();
        server = created;
        refreshDiscovery();
    }

    synchronized boolean isRunning() {
        return server != null;
    }

    synchronized String endpoint() {
        return server == null ? "stopped" : "http://127.0.0.1:" + server.getAddress().getPort();
    }

    synchronized void refreshDiscovery() {
        if (server == null) return;
        try {
            Discovery.write(control, server.getAddress().getPort(), token);
        } catch (IOException failure) {
            throw new IllegalStateException("cannot write discovery file", failure);
        }
    }

    synchronized void stop() {
        HttpServer current = server;
        server = null;
        if (current != null) current.stop(0);
        ExecutorService currentExecutor = executor;
        executor = null;
        if (currentExecutor != null) currentExecutor.shutdownNow();
        Discovery.delete();
    }

    private boolean authenticate(HttpExchange exchange) throws IOException {
        String supplied = exchange.getRequestHeaders().getFirst("X-MCRepl-Token");
        byte[] expectedBytes = token.getBytes(StandardCharsets.UTF_8);
        byte[] suppliedBytes = supplied == null ? new byte[0] : supplied.getBytes(StandardCharsets.UTF_8);
        if (MessageDigest.isEqual(expectedBytes, suppliedBytes)) return true;
        send(exchange, 401, map("ok", Boolean.FALSE, "error", "missing or invalid X-MCRepl-Token"));
        return false;
    }

    private final class InfoHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                if (!authenticate(exchange)) return;
                if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                    send(exchange, 405, map("ok", Boolean.FALSE, "error", "GET required"));
                    return;
                }
                send(exchange, 200, control.snapshot());
            } finally {
                exchange.close();
            }
        }
    }

    private final class ExecHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                if (!authenticate(exchange)) return;
                if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    send(exchange, 405, map("ok", Boolean.FALSE, "error", "POST required"));
                    return;
                }
                Map<String, String> query = query(exchange.getRequestURI());
                String className = query.get("class");
                String methodName = query.containsKey("method") ? query.get("method") : "run";
                String executionMode = query.containsKey("mode") ? query.get("mode") : "async";
                if (className == null || className.isEmpty()) {
                    send(exchange, 400, map("ok", Boolean.FALSE, "error", "missing class query parameter"));
                    return;
                }
                if (!"async".equals(executionMode) && !"server-main".equals(executionMode)
                    && !"client-main".equals(executionMode)) {
                    send(exchange, 400, map("ok", Boolean.FALSE, "error", "unsupported execution mode: " + executionMode));
                    return;
                }
                byte[] bytes = readBounded(exchange.getRequestBody(), MAX_CLASS_BYTES);
                Map<String, Object> response = execute(bytes, className, methodName, executionMode);
                send(exchange, Boolean.TRUE.equals(response.get("ok")) ? 200 : 500, response);
            } catch (IllegalArgumentException badRequest) {
                send(exchange, 400, map("ok", Boolean.FALSE, "error", badRequest.toString()));
            } catch (Throwable failure) {
                send(exchange, 500, failure(failure));
            } finally {
                exchange.close();
            }
        }
    }

    private final class StopHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                if (!authenticate(exchange)) return;
                if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    send(exchange, 405, map("ok", Boolean.FALSE, "error", "POST required"));
                    return;
                }
                send(exchange, 200, map("ok", Boolean.TRUE, "status", "stopping"));
            } finally {
                exchange.close();
            }
            Thread stopThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    control.stopService();
                }
            }, "mcrepl-stop");
            stopThread.setDaemon(true);
            stopThread.start();
        }
    }

    @SuppressWarnings("deprecation")
    private Map<String, Object> execute(byte[] bytes, String className, String methodName, final String executionMode) {
        long start = System.nanoTime();
        try {
            int major = classMajor(bytes);
            int maximum = RuntimeDetector.javaFeature() + 44;
            if (major > maximum) {
                throw new IllegalArgumentException("class major " + major + " exceeds this runtime maximum " + maximum);
            }
            SubmissionClassLoader loader = new SubmissionClassLoader(control.gameClassLoader());
            final Class<?> snippet = loader.define(className, bytes);
            Method selectedMethod;
            boolean selectedMapMethod;
            try {
                selectedMethod = snippet.getDeclaredMethod(methodName, Map.class);
                selectedMapMethod = true;
            } catch (NoSuchMethodException noMapMethod) {
                selectedMethod = snippet.getDeclaredMethod(methodName);
                selectedMapMethod = false;
            }
            final Method method = selectedMethod;
            final boolean mapMethod = selectedMapMethod;
            method.setAccessible(true);
            Callable<ExecutionOutcome> invocation = new Callable<ExecutionOutcome>() {
                @Override
                public ExecutionOutcome call() throws Exception {
                    try {
                        Object instance = Modifier.isStatic(method.getModifiers())
                            ? null : snippet.getDeclaredConstructor().newInstance();
                        Object result = mapMethod
                            ? method.invoke(instance, context(executionMode))
                            : method.invoke(instance);
                        Thread thread = Thread.currentThread();
                        return new ExecutionOutcome(result, thread.getName(), thread.getId());
                    } catch (InvocationTargetException failure) {
                        Throwable cause = failure.getCause();
                        if (cause instanceof Exception) throw (Exception) cause;
                        if (cause instanceof Error) throw (Error) cause;
                        throw failure;
                    }
                }
            };
            ExecutionOutcome outcome;
            if ("server-main".equals(executionMode)) {
                outcome = control.executeServerMain(invocation, 8_000L);
            } else if ("client-main".equals(executionMode)) {
                outcome = control.executeClientMain(invocation, 8_000L);
            } else {
                outcome = invocation.call();
            }
            Map<String, Object> response = map("ok", Boolean.TRUE, "result", String.valueOf(outcome.result));
            response.put("classMajor", Integer.valueOf(major));
            response.put("executionMode", executionMode);
            response.put("threadName", outcome.threadName);
            response.put("threadId", Long.valueOf(outcome.threadId));
            response.put("durationMs", Long.valueOf((System.nanoTime() - start) / 1_000_000L));
            return response;
        } catch (Throwable failure) {
            Throwable real = failure;
            while (real instanceof InvocationTargetException && real.getCause() != null) real = real.getCause();
            Map<String, Object> response = failure(real);
            response.put("durationMs", Long.valueOf((System.nanoTime() - start) / 1_000_000L));
            return response;
        }
    }

    private Map<String, Object> context(String executionMode) {
        Map<String, Object> context = new LinkedHashMap<String, Object>();
        context.put("instrumentation", control.instrumentation());
        context.put("activationModes", control.activationModes());
        context.put("runtime", RuntimeDetector.detect(control.instrumentation(), control.gameClassLoader()));
        context.put("executionMode", executionMode);
        return context;
    }

    private static final class ExecutionOutcome {
        final Object result;
        final String threadName;
        final long threadId;

        ExecutionOutcome(Object result, String threadName, long threadId) {
            this.result = result;
            this.threadName = threadName;
            this.threadId = threadId;
        }
    }

    private static int classMajor(byte[] bytes) {
        if (bytes.length < 8 || bytes[0] != (byte) 0xca || bytes[1] != (byte) 0xfe
            || bytes[2] != (byte) 0xba || bytes[3] != (byte) 0xbe) {
            throw new IllegalArgumentException("request body is not a JVM class file");
        }
        return ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff);
    }

    private static byte[] readBounded(InputStream input, int maximum) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) >= 0) {
            total += read;
            if (total > maximum) throw new IllegalArgumentException("request exceeds " + maximum + " bytes");
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static Map<String, String> query(URI uri) {
        Map<String, String> result = new LinkedHashMap<String, String>();
        String raw = uri.getRawQuery();
        if (raw == null || raw.isEmpty()) return result;
        for (String pair : raw.split("&")) {
            int equals = pair.indexOf('=');
            String key = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            try {
                result.put(
                    java.net.URLDecoder.decode(key, "UTF-8"),
                    java.net.URLDecoder.decode(value, "UTF-8"));
            } catch (java.io.UnsupportedEncodingException impossible) {
                throw new AssertionError(impossible);
            }
        }
        return result;
    }

    private static Map<String, Object> failure(Throwable failure) {
        return map(
            "ok", Boolean.FALSE,
            "error", failure.getClass().getName() + ": " + String.valueOf(failure.getMessage()));
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < pairs.length; i += 2) result.put(String.valueOf(pairs[i]), pairs[i + 1]);
        return result;
    }

    private static void send(HttpExchange exchange, int status, Map<String, ?> body) throws IOException {
        byte[] bytes = Json.encode(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static final class SubmissionClassLoader extends ClassLoader {
        SubmissionClassLoader(ClassLoader parent) {
            super(parent);
        }

        Class<?> define(String name, byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    private static final class DaemonThreadFactory implements java.util.concurrent.ThreadFactory {
        private int number;

        @Override
        public synchronized Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "mcrepl-http-" + (++number));
            thread.setDaemon(true);
            return thread;
        }
    }
}
