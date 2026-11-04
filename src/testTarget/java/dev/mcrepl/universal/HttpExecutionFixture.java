package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import fixture.HttpFixtureSnippet;

/** Real loopback regression for transport admission, recovery, and CLI query encoding. */
public final class HttpExecutionFixture {
    private static final String TOKEN = "transport-fixture";

    public static void main(String[] arguments) throws Exception {
        String originalTemp = System.getProperty("java.io.tmpdir");
        Path temporary = Files.createTempDirectory("mcrepl-http-fixture-");
        System.setProperty("java.io.tmpdir", temporary.toString());
        CountDownLatch entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        System.getProperties().put("mcrepl.fixture.entered", entered);
        System.getProperties().put("mcrepl.fixture.release", release);
        Control control = new Control("transport-fixture");
        HttpExecutionService service = new HttpExecutionService(control, AgentOptions.parse("token=" + TOKEN));
        ExecutorService clients = Executors.newFixedThreadPool(2);
        try {
            service.start();
            final String endpoint = service.endpoint();
            final String pid = ProcessIds.current();
            final byte[] first = bytes(HttpFixtureSnippet.A.class);
            final byte[] second = bytes(HttpFixtureSnippet.B.class);
            check(Boolean.TRUE.equals(Json.decodeObject(Main.request(pid, "POST",
                "/exec?class=" + Main.encode(HttpFixtureSnippet.Resident.class.getName()),
                bytes(HttpFixtureSnippet.Resident.class))).get("installed")), "resident installed");
            Future<String> a = clients.submit(() -> Main.request(pid, "POST",
                "/exec?class=" + Main.encode(HttpFixtureSnippet.A.class.getName()), first));
            Future<String> b = clients.submit(() -> Main.request(pid, "POST",
                "/exec?class=" + Main.encode(HttpFixtureSnippet.B.class.getName()), second));
            check(entered.await(5L, TimeUnit.SECONDS), "both nested entry classes started");
            check(!a.isDone() && !b.isDone(), "both requests remain blocked");
            for (int i = 0; i < 4; i++) {
                check(status(endpoint, "POST", "/exec", TOKEN) == 503, "excess execution rejected");
                check(status(endpoint, "POST", "/uninstall?class=absent", TOKEN) == 404,
                    "uninstall has its own admission while executions block");
            }
            Map<String, Object> resident = Json.decodeObject(Main.lifecycleRequest(pid,
                "/uninstall?class=" + Main.encode(HttpFixtureSnippet.Resident.class.getName())));
            check("uninstalled".equals(resident.get("status")),
                "unrelated resident REPL uninstalls while both execution slots block");
            for (String path : new String[] {"/ping", "/info", "/installed"}) {
                check(status(endpoint, "GET", path, TOKEN) == 200, path + " remains responsive");
            }
            check(status(endpoint, "POST", "/exec", "wrong-token") == 401, "auth before admission");
            check(status(endpoint, "GET", "/exec", TOKEN) == 405, "method check before admission");
            check(status(endpoint, "POST", "/stop", TOKEN) == 500,
                "stop responds with restoration failure while installations are running");
            check(!a.isDone() && !b.isDone(), "control requests do not unblock snippets");
            release.countDown();
            check(Boolean.TRUE.equals(Json.decodeObject(a.get(5L, TimeUnit.SECONDS)).get("ok")), "first completed");
            check(Boolean.TRUE.equals(Json.decodeObject(b.get(5L, TimeUnit.SECONDS)).get("ok")), "second completed");
            for (int i = 0; i < 4; i++) {
                check(status(endpoint, "POST", "/exec", TOKEN) == 400, "invalid request releases permit");
            }
            for (Class<?> type : new Class<?>[] {HttpFixtureSnippet.A.class, HttpFixtureSnippet.B.class}) {
                Map<String, Object> removed = Json.decodeObject(Main.lifecycleRequest(pid,
                    "/uninstall?class=" + Main.encode(type.getName())));
                check("uninstalled".equals(removed.get("status")), "nested-class uninstall identity");
            }
            String response = Main.request(pid, "POST", "/exec?class="
                + Main.encode(HttpFixtureSnippet.Quick.class.getName()) + "&method=" + Main.encode("run$value"),
                bytes(HttpFixtureSnippet.Quick.class));
            check("encoded-method".equals(Json.decodeObject(response).get("result")), "method encoded once");
            String identity = "query.$+% &\u00e9";
            Map<String, Object> absent = Json.decodeObject(Main.lifecycleRequest(pid,
                "/uninstall?class=" + Main.encode(identity) + "&ifPresent=true"));
            check(identity.equals(absent.get("identity")), "reserved and Unicode query characters round-trip");
            System.out.println("HTTP admission and query encoding fixture passed");
        } finally {
            release.countDown();
            clients.shutdownNow();
            clients.awaitTermination(5L, TimeUnit.SECONDS);
            service.stop();
            System.getProperties().remove("mcrepl.fixture.entered");
            System.getProperties().remove("mcrepl.fixture.release");
            System.setProperty("java.io.tmpdir", originalTemp);
            Files.deleteIfExists(temporary.resolve(Discovery.directory().getName()));
            Files.deleteIfExists(temporary);
        }
    }

    private static int status(String endpoint, String method, String path, String token) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint + path).openConnection();
        connection.setConnectTimeout(2_000);
        connection.setReadTimeout(2_000);
        connection.setRequestMethod(method);
        connection.setRequestProperty("X-MCRepl-Token", token);
        if ("POST".equals(method)) {
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(0);
            connection.getOutputStream().close();
        }
        try {
            int status = connection.getResponseCode();
            InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (input != null) {
                try { while (input.read() != -1) {} } finally { input.close(); }
            }
            return status;
        } finally { connection.disconnect(); }
    }

    private static byte[] bytes(Class<?> type) throws Exception {
        InputStream input = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class");
        if (input == null) throw new AssertionError("missing fixture class: " + type);
        try {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) >= 0) result.write(buffer, 0, count);
            return result.toByteArray();
        } finally { input.close(); }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
