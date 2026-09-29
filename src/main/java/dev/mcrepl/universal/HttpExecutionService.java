package dev.mcrepl.universal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class HttpExecutionService {
    private static final long SYNCHRONIZED_EXECUTION_TIMEOUT_MILLIS = 120_000L;
    // At most two of the four transport workers may wait for submitted work.
    private final Semaphore executionRequests = new Semaphore(2);
    private final Control control;
    private final AgentOptions options;
    private String token;
    private java.io.File discoveryFile;
    private HttpServer server;
    private ExecutorService transportExecutor;
    private ExecutorService executionExecutor;

    HttpExecutionService(Control control, AgentOptions options) {
        this.control = control;
        this.options = options;
        this.token = options.token == null || options.token.isEmpty() ? randomToken() : options.token;
        this.discoveryFile = options.discoveryFile == null
            ? Discovery.file(ProcessIds.current()) : options.discoveryFile;
    }

    synchronized void start() throws IOException {
        if (server != null) return;
        HttpServer created = HttpServer.create(new InetSocketAddress("127.0.0.1", options.port), 0);
        ExecutorService createdTransport = new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(64), new DaemonThreadFactory("mcrepl-http"),
            new ThreadPoolExecutor.AbortPolicy());
        ExecutorService createdExecution = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(32), new DaemonThreadFactory("mcrepl-exec"),
            new ThreadPoolExecutor.AbortPolicy());
        created.setExecutor(createdTransport);
        created.createContext("/ping", new PingHandler());
        created.createContext("/target", new TargetHandler());
        created.createContext("/info", new InfoHandler());
        created.createContext("/exec", new ExecHandler());
        created.createContext("/installed", new InstalledHandler());
        created.createContext("/uninstall", new UninstallHandler());
        created.createContext("/stop", new StopHandler());
        try {
            created.start();
            Discovery.write(control, created.getAddress().getPort(), token, discoveryFile);
            server = created;
            transportExecutor = createdTransport;
            executionExecutor = createdExecution;
        } catch (Throwable failure) {
            created.stop(0);
            createdTransport.shutdownNow();
            createdExecution.shutdownNow();
            if (failure instanceof IOException) throw (IOException) failure;
            if (failure instanceof RuntimeException) throw (RuntimeException) failure;
            throw new IOException("cannot start local execution service", failure);
        }
    }

    synchronized boolean isRunning() {
        return server != null;
    }

    synchronized String endpoint() {
        return server == null ? "stopped" : "http://127.0.0.1:" + server.getAddress().getPort();
    }

    synchronized Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("running", Boolean.valueOf(server != null));
        putExecutorState(result, "transport", transportExecutor);
        putExecutorState(result, "execution", executionExecutor);
        return result;
    }

    private static void putExecutorState(Map<String, Object> result, String prefix, ExecutorService executor) {
        if (!(executor instanceof ThreadPoolExecutor)) return;
        ThreadPoolExecutor pool = (ThreadPoolExecutor) executor;
        result.put(prefix + "Active", Integer.valueOf(pool.getActiveCount()));
        result.put(prefix + "Queued", Integer.valueOf(pool.getQueue().size()));
    }

    synchronized void refreshDiscovery() {
        if (server == null) return;
        try {
            Discovery.write(control, server.getAddress().getPort(), token, discoveryFile);
        } catch (IOException failure) {
            throw new IllegalStateException("cannot write discovery file", failure);
        }
    }

    synchronized void reconfigure(AgentOptions updated) {
        if (server == null) return;
        String previousToken = token;
        java.io.File previousFile = discoveryFile;
        if (updated.token != null && !updated.token.isEmpty()) token = updated.token;
        if (updated.discoveryFile != null) discoveryFile = updated.discoveryFile;
        try {
            refreshDiscovery();
            if (!previousFile.equals(discoveryFile)) Discovery.delete(previousFile);
        } catch (RuntimeException failure) {
            java.io.File failedFile = discoveryFile;
            token = previousToken;
            discoveryFile = previousFile;
            if (!previousFile.equals(failedFile)) Discovery.delete(failedFile);
            try { refreshDiscovery(); } catch (RuntimeException ignored) {}
            throw failure;
        }
    }

    synchronized void stop() {
        HttpServer current = server;
        server = null;
        if (current != null) current.stop(0);
        ExecutorService currentTransport = transportExecutor;
        transportExecutor = null;
        if (currentTransport != null) currentTransport.shutdownNow();
        ExecutorService currentExecution = executionExecutor;
        executionExecutor = null;
        if (currentExecution != null) currentExecution.shutdownNow();
        java.io.File currentDiscovery = discoveryFile;
        if (Discovery.file(ProcessIds.current()).equals(currentDiscovery)) Discovery.delete();
        else Discovery.delete(currentDiscovery);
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

    private final class PingHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                if (!authenticate(exchange)) return;
                if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                    send(exchange, 405, map("ok", Boolean.FALSE, "error", "GET required"));
                    return;
                }
                send(exchange, 200, map(
                    "ok", Boolean.TRUE,
                    "pid", ProcessIds.current(),
                    "protocol", Integer.valueOf(Bootstrap.PROTOCOL)));
            } finally {
                exchange.close();
            }
        }
    }

    private final class TargetHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                if (!authenticate(exchange)) return;
                if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                    send(exchange, 405, map("ok", Boolean.FALSE, "error", "GET required"));
                    return;
                }
                send(exchange, 200, control.targetSelection());
            } finally {
                exchange.close();
            }
        }
    }

    private final class ExecHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            boolean admitted = false;
            try {
                if (!authenticate(exchange)) return;
                if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    send(exchange, 405, map("ok", Boolean.FALSE, "error", "POST required"));
                    return;
                }
                admitted = executionRequests.tryAcquire();
                if (!admitted) {
                    send(exchange, 503, map("ok", Boolean.FALSE,
                        "code", "execution-busy", "error", "execution request limit reached"));
                    return;
                }
                Map<String, String> query = query(exchange.getRequestURI());
                String className = query.get("class");
                String methodName = query.containsKey("method") ? query.get("method") : "run";
                String executionMode = query.containsKey("mode") ? query.get("mode") : "async";
                boolean replace = "true".equalsIgnoreCase(query.get("replace"));
                if (className == null || className.isEmpty()) {
                    send(exchange, 400, map("ok", Boolean.FALSE, "error", "missing class query parameter"));
                    return;
                }
                if (!"async".equals(executionMode) && !"server-main".equals(executionMode)
                    && !"client-main".equals(executionMode)) {
                    send(exchange, 400, map("ok", Boolean.FALSE, "error", "unsupported execution mode: " + executionMode));
                    return;
                }
                String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
                boolean archive = contentType != null
                    && contentType.toLowerCase(java.util.Locale.ROOT)
                        .startsWith(SubmissionArchive.CONTENT_TYPE);
                int maximumRequest = archive
                    ? SubmissionArchive.MAX_ARCHIVE_BYTES : SubmissionArchive.MAX_CLASS_BYTES;
                byte[] bytes = readBounded(exchange.getRequestBody(), maximumRequest);
                SubmissionArchive.Decoded submission = archive
                    ? SubmissionArchive.decode(bytes, RuntimeDetector.javaFeature())
                    : SubmissionArchive.single(className, bytes, RuntimeDetector.javaFeature());
                ExecutionRequirements requirements = ExecutionRequirements.fromClasses(submission.classes);
                java.util.List<String> missing = requirements.missingFrom(control.targetSelection());
                if (!missing.isEmpty()) {
                    Map<String, Object> response = map(
                        "ok", Boolean.FALSE,
                        "code", "capability-required",
                        "missing", missing,
                        "requirements", requirements.manifest(),
                        "upgrade", "attach the mcREPL agent to this PID and retry");
                    send(exchange, 409, response);
                    return;
                }
                if (!submission.classes.containsKey(className)) {
                    send(exchange, 400, map(
                        "ok", Boolean.FALSE,
                        "error", "entry class is absent from submission: " + className));
                    return;
                }
                ExecutorService currentExecution = executionExecutor;
                if (currentExecution == null) {
                    send(exchange, 503, map("ok", Boolean.FALSE, "error", "execution service is stopping"));
                    return;
                }
                Future<Map<String, Object>> submitted;
                try {
                    submitted = currentExecution.submit(new ExecuteRequest(
                        submission, className, methodName, executionMode, sha256(bytes), replace));
                } catch (RejectedExecutionException saturated) {
                    send(exchange, 503, map("ok", Boolean.FALSE,
                        "error", "execution queue is full; existing snippets may be nonterminating"));
                    return;
                }
                Map<String, Object> response;
                try {
                    response = submitted.get();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    send(exchange, 503, map("ok", Boolean.FALSE, "error", "request interrupted; result unknown"));
                    return;
                } catch (ExecutionException impossible) {
                    response = failure(impossible.getCause());
                }
                int status = Boolean.TRUE.equals(response.get("ok")) ? 200
                    : "already-installed".equals(response.get("code")) ? 409
                    : "lifecycle-busy".equals(response.get("code")) ? 409
                    : "service-stopping".equals(response.get("code")) ? 503
                    : Boolean.TRUE.equals(response.get("timedOut")) ? 504 : 500;
                send(exchange, status, response);
            } catch (IllegalArgumentException badRequest) {
                send(exchange, 400, map("ok", Boolean.FALSE, "error", badRequest.toString()));
            } catch (Throwable failure) {
                send(exchange, 500, failure(failure));
            } finally {
                if (admitted) executionRequests.release();
                exchange.close();
            }
        }
    }

    private final class InstalledHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                if (!authenticate(exchange)) return;
                if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                    send(exchange, 405, map("ok", Boolean.FALSE, "error", "GET required"));
                    return;
                }
                send(exchange, 200, control.installedReplManager().snapshot());
            } finally {
                exchange.close();
            }
        }
    }

    private final class UninstallHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            boolean admitted = false;
            try {
                if (!authenticate(exchange)) return;
                if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    send(exchange, 405, map("ok", Boolean.FALSE, "error", "POST required"));
                    return;
                }
                admitted = executionRequests.tryAcquire();
                if (!admitted) {
                    send(exchange, 503, map("ok", Boolean.FALSE,
                        "code", "execution-busy", "error", "execution request limit reached"));
                    return;
                }
                Map<String, String> query = query(exchange.getRequestURI());
                String identity = query.get("class");
                boolean ifPresent = "true".equalsIgnoreCase(query.get("ifPresent"));
                if (identity == null || identity.isEmpty()) {
                    send(exchange, 400, map(
                        "ok", Boolean.FALSE, "error", "missing class query parameter"));
                    return;
                }
                InstalledReplManager.Removal removal =
                    control.installedReplManager().removal(identity);
                if (removal == null) {
                    Map<String, Object> absent = map(
                        "ok", Boolean.valueOf(ifPresent),
                        "status", "not-installed",
                        "identity", identity);
                    if (!ifPresent) absent.put("error", "REPL " + identity + " is not installed");
                    send(exchange, ifPresent ? 200 : 404, absent);
                    return;
                }
                ExecutorService currentExecution = executionExecutor;
                if (currentExecution == null) {
                    send(exchange, 503, map(
                        "ok", Boolean.FALSE, "error", "execution service is stopping"));
                    return;
                }
                Future<Map<String, Object>> submitted;
                try {
                    submitted = currentExecution.submit(new UninstallRequest(removal));
                } catch (RejectedExecutionException saturated) {
                    send(exchange, 503, map(
                        "ok", Boolean.FALSE,
                        "error", "execution queue is full; existing snippets may be nonterminating"));
                    return;
                }
                Map<String, Object> response;
                try {
                    response = submitted.get();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    send(exchange, 503, map(
                        "ok", Boolean.FALSE, "error", "request interrupted; result unknown"));
                    return;
                } catch (ExecutionException failure) {
                    response = executionFailure(failure.getCause());
                }
                int status = Boolean.TRUE.equals(response.get("ok")) ? 200
                    : "stale-generation".equals(response.get("code")) ? 409
                    : Boolean.TRUE.equals(response.get("timedOut")) ? 504 : 500;
                send(exchange, status, response);
            } catch (IllegalArgumentException badRequest) {
                send(exchange, 400, map("ok", Boolean.FALSE, "error", badRequest.toString()));
            } catch (Throwable failure) {
                send(exchange, 500, failure(failure));
            } finally {
                if (admitted) executionRequests.release();
                exchange.close();
            }
        }
    }

    private final class StopHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            boolean stopEndpoint = false;
            try {
                if (!authenticate(exchange)) return;
                if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    send(exchange, 405, map("ok", Boolean.FALSE, "error", "POST required"));
                    return;
                }
                Map<String, Object> restoration = control.restoreHooksForStop();
                stopEndpoint = Boolean.TRUE.equals(restoration.get("restorationVerified"));
                restoration.put("status", stopEndpoint ? "stopping" : "restore-failed; service remains available");
                send(exchange, stopEndpoint ? 200 : 500, restoration);
            } finally {
                exchange.close();
            }
            if (!stopEndpoint) return;
            Thread stopThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    control.stopEndpoint();
                }
            }, "mcrepl-stop");
            stopThread.setDaemon(true);
            stopThread.start();
        }
    }

    @SuppressWarnings("deprecation")
    private Map<String, Object> execute(
        SubmissionArchive.Decoded submission,
        String className,
        String methodName,
        final String executionMode,
        final String payloadSha256,
        boolean replace) {
        long start = System.nanoTime();
        InstalledReplManager.PreparedRun prepared = null;
        boolean readyForRun = false;
        try {
            SubmissionClassLoader loader = new SubmissionClassLoader(
                control.gameClassLoader(), submission.classes, submission.resources);
            final Class<?> snippet = loader.loadSubmitted(className);
            Method selectedMethod;
            try {
                selectedMethod = snippet.getDeclaredMethod(methodName, Map.class);
            } catch (NoSuchMethodException noMapMethod) {
                selectedMethod = snippet.getDeclaredMethod(methodName);
            }
            final Method method = selectedMethod;
            method.setAccessible(true);
            final Method cleanupMethod = cleanupMethod(snippet);
            prepared = control.installedReplManager().prepare(
                className,
                payloadSha256,
                submission.classes.size(),
                submission.maximumClassMajor,
                loader,
                snippet,
                method,
                cleanupMethod,
                executionMode,
                replace);
            final InstalledReplManager.PreparedRun run = prepared;
            String previousMode = run.previousExecutionMode();
            if (previousMode != null) {
                control.executeLifecycleMode(new Callable<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> call() throws Exception {
                        return control.installedReplManager().uninstallPrevious(run);
                    }
                }, previousMode, SYNCHRONIZED_EXECUTION_TIMEOUT_MILLIS);
            }
            readyForRun = true;
            Callable<ExecutionOutcome> invocation = new Callable<ExecutionOutcome>() {
                @Override
                public ExecutionOutcome call() throws Exception {
                    InstalledReplManager.RunOutcome result =
                        control.installedReplManager().execute(run);
                    Thread thread = Thread.currentThread();
                    return new ExecutionOutcome(
                        result.result, thread.getName(), thread.getId(),
                        result.installed, result.identity, result.generation);
                }
            };
            ExecutionOutcome outcome = control.executeMode(
                invocation, executionMode, SYNCHRONIZED_EXECUTION_TIMEOUT_MILLIS);
            Map<String, Object> response = map("ok", Boolean.TRUE, "result", safeString(outcome.result));
            response.put("classMajor", Integer.valueOf(submission.maximumClassMajor));
            response.put("classCount", Integer.valueOf(submission.classes.size()));
            response.put("resourceCount", Integer.valueOf(submission.resources.size()));
            response.put("executionMode", executionMode);
            response.put("threadName", outcome.threadName);
            response.put("threadId", Long.valueOf(outcome.threadId));
            response.put("installed", Boolean.valueOf(outcome.installed));
            if (outcome.installed) {
                response.put("installationIdentity", outcome.identity);
                response.put("installationGeneration", Long.valueOf(outcome.generation));
            }
            response.put("durationMs", Long.valueOf((System.nanoTime() - start) / 1_000_000L));
            return response;
        } catch (Throwable failure) {
            boolean startedTimeout =
                failure instanceof MainThreadDispatcher.ExecutionStartedTimeoutException
                    || failure instanceof Control.LifecycleStartedTimeoutException;
            if (prepared != null && (!startedTimeout || !readyForRun)) {
                control.installedReplManager().cancel(
                    prepared, startedTimeout && !readyForRun);
            }
            Throwable real = failure;
            while (real instanceof InvocationTargetException && real.getCause() != null) real = real.getCause();
            Map<String, Object> response = executionFailure(real);
            if (real instanceof InstalledReplManager.AlreadyInstalledException) {
                response.put("code", "already-installed");
                response.put("identity",
                    ((InstalledReplManager.AlreadyInstalledException) real).identity);
            } else if (real instanceof InstalledReplManager.ServiceStoppingException) {
                response.put("code", "service-stopping");
            } else if (real instanceof InstalledReplManager.LifecycleBusyException) {
                response.put("code", "lifecycle-busy");
            }
            response.put("durationMs", Long.valueOf((System.nanoTime() - start) / 1_000_000L));
            return response;
        }
    }

    private static Method cleanupMethod(Class<?> snippet) {
        final Method cleanup;
        try {
            cleanup = snippet.getDeclaredMethod("uninstall", Map.class);
        } catch (NoSuchMethodException absent) {
            return null;
        }
        if (!Modifier.isStatic(cleanup.getModifiers())) {
            throw new IllegalArgumentException("cleanup method must be static: "
                + snippet.getName() + ".uninstall(java.util.Map)");
        }
        cleanup.setAccessible(true);
        return cleanup;
    }

    private static final class ExecutionOutcome {
        final Object result;
        final String threadName;
        final long threadId;
        final boolean installed;
        final String identity;
        final long generation;

        ExecutionOutcome(
            Object result,
            String threadName,
            long threadId,
            boolean installed,
            String identity,
            long generation) {
            this.result = result;
            this.threadName = threadName;
            this.threadId = threadId;
            this.installed = installed;
            this.identity = identity;
            this.generation = generation;
        }
    }

    private final class ExecuteRequest implements Callable<Map<String, Object>> {
        private final SubmissionArchive.Decoded submission;
        private final String className;
        private final String methodName;
        private final String executionMode;
        private final String payloadSha256;
        private final boolean replace;

        ExecuteRequest(
            SubmissionArchive.Decoded submission,
            String className,
            String methodName,
            String executionMode,
            String payloadSha256,
            boolean replace) {
            this.submission = submission;
            this.className = className;
            this.methodName = methodName;
            this.executionMode = executionMode;
            this.payloadSha256 = payloadSha256;
            this.replace = replace;
        }

        @Override
        public Map<String, Object> call() {
            return execute(
                submission, className, methodName, executionMode, payloadSha256, replace);
        }
    }

    private final class UninstallRequest implements Callable<Map<String, Object>> {
        private final InstalledReplManager.Removal removal;

        UninstallRequest(InstalledReplManager.Removal removal) {
            this.removal = removal;
        }

        @Override
        public Map<String, Object> call() {
            try {
                return control.executeLifecycleMode(new Callable<Map<String, Object>>() {
                    @Override
                    public Map<String, Object> call() throws Exception {
                        return control.installedReplManager().uninstall(removal);
                    }
                }, removal.executionMode, SYNCHRONIZED_EXECUTION_TIMEOUT_MILLIS);
        } catch (Throwable failure) {
            Map<String, Object> response = executionFailure(failure);
            if (failure instanceof InstalledReplManager.StaleGenerationException) {
                response.put("code", "stale-generation");
            }
            return response;
        }
        }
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

    private static String safeString(Object value) {
        try {
            return String.valueOf(value);
        } catch (Throwable failure) {
            return "<toString failed: " + failure.getClass().getName() + '>';
        }
    }

    private static Map<String, Object> executionFailure(Throwable failure) {
        Throwable real = failure;
        while (real instanceof InvocationTargetException && real.getCause() != null) {
            real = real.getCause();
        }
        Map<String, Object> response = failure(real);
        if (real instanceof TimeoutException) response.put("timedOut", Boolean.TRUE);
        if (real instanceof MainThreadDispatcher.ExecutionStartedTimeoutException) {
            MainThreadDispatcher.ExecutionStartedTimeoutException started =
                (MainThreadDispatcher.ExecutionStartedTimeoutException) real;
            response.put("executionState", "running-result-unknown");
            response.put("taskId", Long.valueOf(started.taskId));
            response.put("lane", started.lane);
        } else if (real instanceof Control.LifecycleStartedTimeoutException) {
            Control.LifecycleStartedTimeoutException started =
                (Control.LifecycleStartedTimeoutException) real;
            response.put("executionState", "cleanup-running-result-unknown");
            response.put("taskId", Long.valueOf(started.taskId));
            response.put("lane", "async-lifecycle");
        }
        return response;
    }

    private static String sha256(byte[] bytes) {
        final byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        StringBuilder result = new StringBuilder(digest.length * 2);
        for (byte value : digest) result.append(String.format("%02x", value & 0xff));
        return result.toString();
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

    static final class SubmissionClassLoader extends ClassLoader {
        private static final String MCREPL_API_PREFIX = "dev.mcrepl.api.";
        private final Map<String, byte[]> definitions;
        private final Map<String, byte[]> resources;
        private final ClassLoader apiLoader;

        SubmissionClassLoader(
            ClassLoader parent,
            Map<String, byte[]> definitions,
            Map<String, byte[]> resources) {
            super(parent);
            this.definitions =
                new java.util.concurrent.ConcurrentHashMap<String, byte[]>(definitions);
            this.resources = copyBytes(resources);
            this.apiLoader = HttpExecutionService.class.getClassLoader();
        }

        Class<?> loadSubmitted(String name) throws ClassNotFoundException {
            if (!definitions.containsKey(name)) {
                throw new ClassNotFoundException("entry class is absent from submission: " + name);
            }
            return loadClass(name);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null && name.startsWith(MCREPL_API_PREFIX)) {
                    loaded = Class.forName(name, false, apiLoader);
                }
                if (loaded == null && definitions.containsKey(name)) loaded = findClass(name);
                if (loaded == null) loaded = super.loadClass(name, false);
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = definitions.get(name);
            if (bytes == null) throw new ClassNotFoundException(name);
            Class<?> defined = defineClass(name, bytes, 0, bytes.length);
            definitions.remove(name);
            return defined;
        }

        @Override
        public URL getResource(String name) {
            URL own = findResource(name);
            if (own != null) return own;
            ClassLoader parent = getParent();
            return parent == null ? ClassLoader.getSystemResource(name) : parent.getResource(name);
        }

        @Override
        protected URL findResource(String name) {
            byte[] bytes = resources.get(name);
            if (bytes == null) return null;
            try {
                String token = Integer.toHexString(System.identityHashCode(this))
                    + '/' + Integer.toHexString(name.hashCode());
                return new URL(null, "mcrepl-resource:/" + token, new ResourceHandler(bytes));
            } catch (MalformedURLException impossible) {
                throw new AssertionError(impossible);
            }
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            List<URL> result = new ArrayList<URL>();
            URL own = findResource(name);
            if (own != null) result.add(own);
            ClassLoader parent = getParent();
            Enumeration<URL> inherited = parent == null
                ? ClassLoader.getSystemResources(name)
                : parent.getResources(name);
            while (inherited.hasMoreElements()) result.add(inherited.nextElement());
            return Collections.enumeration(result);
        }

        @Override
        protected Enumeration<URL> findResources(String name) {
            URL own = findResource(name);
            return own == null
                ? Collections.enumeration(Collections.<URL>emptyList())
                : Collections.enumeration(Collections.singletonList(own));
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            byte[] bytes = resources.get(name);
            return bytes == null ? super.getResourceAsStream(name) : new ByteArrayInputStream(bytes);
        }

        private static Map<String, byte[]> copyBytes(Map<String, byte[]> input) {
            Map<String, byte[]> result = new LinkedHashMap<String, byte[]>();
            for (Map.Entry<String, byte[]> entry : input.entrySet()) {
                result.put(entry.getKey(), entry.getValue().clone());
            }
            return result;
        }
    }

    private static final class ResourceHandler extends URLStreamHandler {
        private final byte[] bytes;

        ResourceHandler(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        protected URLConnection openConnection(URL url) {
            return new URLConnection(url) {
                @Override
                public void connect() {
                    connected = true;
                }

                @Override
                public int getContentLength() {
                    return bytes.length;
                }

                @Override
                public long getContentLengthLong() {
                    return bytes.length;
                }

                @Override
                public InputStream getInputStream() {
                    connect();
                    return new ByteArrayInputStream(bytes);
                }
            };
        }
    }

    private static final class DaemonThreadFactory implements java.util.concurrent.ThreadFactory {
        private final String prefix;
        private int number;

        DaemonThreadFactory(String prefix) {
            this.prefix = prefix;
        }

        @Override
        public synchronized Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, prefix + "-" + (++number));
            thread.setDaemon(true);
            return thread;
        }
    }
}
