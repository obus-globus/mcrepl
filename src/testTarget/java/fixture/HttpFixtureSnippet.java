package fixture;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Distinct submission identities that block until the transport fixture releases them. */
public final class HttpFixtureSnippet {
    public static Object block() throws Exception {
        ((CountDownLatch) System.getProperties().get("mcrepl.fixture.entered")).countDown();
        if (!((CountDownLatch) System.getProperties().get("mcrepl.fixture.release"))
            .await(30L, TimeUnit.SECONDS)) throw new IllegalStateException("fixture release timed out");
        return "finished";
    }
    public static final class A {
        public static Object run() throws Exception { return block(); }
        public static Object uninstall(Map<String, Object> context) { return "removed"; }
    }
    public static final class B {
        public static Object run() throws Exception { return block(); }
        public static Object uninstall(Map<String, Object> context) { return "removed"; }
    }
    public static final class Resident {
        public static Object run() { return "resident"; }
        public static Object uninstall(Map<String, Object> context) { return "removed"; }
    }
    public static final class Quick {
        public static Object run$value() { return "encoded-method"; }
    }
}
