package dev.mcrepl.universal;

/** Fast verification for native resource integrity, platform routing, and backend selection. */
public final class AttachBackendFixture {
    private AttachBackendFixture() {}

    public static void main(String[] arguments) throws Exception {
        expectResource("Windows 11", "amd64", "jattach-windows-x64.exe");
        expectResource("Linux", "x86_64", "jattach-linux-x64");
        expectResource("Linux", "aarch64", "jattach-linux-arm64");
        expectResource("Mac OS X", "x86_64", "jattach-macos");
        expectResource("Mac OS X", "arm64", "jattach-macos");
        expectResource("Windows 11", "aarch64", null);
        expectResource("FreeBSD", "amd64", null);

        Jattach.verifyBundledResources();

        String self = ProcessIds.current();
        boolean discoveredSelf = false;
        for (JvmDiscovery.Jvm candidate : JvmDiscovery.list()) {
            if (self.equals(candidate.pid)) discoveredSelf = true;
        }
        if (!discoveredSelf) throw new AssertionError("JVM discovery did not include the current process " + self);

        if (Attacher.hasJdkAttach()) {
            Class<?> loadFailure = Class.forName("com.sun.tools.attach.AgentLoadException");
            Exception java8Success = (Exception) loadFailure.getConstructor(String.class)
                .newInstance("Failed to load agent library: 0");
            Exception java8Failure = (Exception) loadFailure.getConstructor(String.class)
                .newInstance("Failed to load agent library: 100");
            if (!Attacher.isJava8LoadSuccess(java8Success) || Attacher.isJava8LoadSuccess(java8Failure)
                || Attacher.isJava8LoadSuccess(new java.io.IOException("0"))) {
                throw new AssertionError("Java 8 load reply classification is wrong");
            }
        }

        System.out.println("PASS: attach backends; jdk.attach=" + Attacher.hasJdkAttach()
            + " native=" + Jattach.isSupportedPlatform());
    }

    private static void expectResource(String os, String arch, String expected) {
        String actual = Jattach.resourceFor(os, arch);
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(os + " / " + arch + " mapped to " + actual + ", expected " + expected);
        }
    }
}
