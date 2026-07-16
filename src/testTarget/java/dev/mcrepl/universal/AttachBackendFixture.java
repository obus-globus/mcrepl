package dev.mcrepl.universal;

import java.util.Properties;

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

        Properties same = new Properties();
        same.setProperty("java.specification.version", String.valueOf(RuntimeDetector.javaFeature()));
        if (Attacher.isCrossJava(same)) throw new AssertionError("current Java was classified as cross-Java");
        Properties different = new Properties();
        different.setProperty("java.specification.version", RuntimeDetector.javaFeature() == 8 ? "25" : "1.8");
        if (!Attacher.isCrossJava(different)) throw new AssertionError("different Java was not cross-Java");

        String self = ProcessIds.current();
        boolean discoveredSelf = false;
        for (JvmDiscovery.Jvm candidate : JvmDiscovery.list()) {
            if (self.equals(candidate.pid)) discoveredSelf = true;
        }
        if (!discoveredSelf) throw new AssertionError("JVM discovery did not include the current process " + self);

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
