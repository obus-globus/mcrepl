package dev.mcrepl.universal;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.Properties;

/** Verifies explicit discovery paths independently of the target JVM's java.io.tmpdir. */
public final class DiscoveryFixture {
    private DiscoveryFixture() {}

    public static void main(String[] arguments) throws Exception {
        File root = Files.createTempDirectory("mcrepl-discovery-fixture-").toFile();
        File targetTemp = new File(root, "target-temp");
        File injectorTemp = new File(new File(root, "injector-temp"), Discovery.directory().getName());
        if (!targetTemp.mkdirs() || !injectorTemp.mkdirs()) {
            throw new IllegalStateException("cannot create discovery fixture directories");
        }
        String previous = System.getProperty("java.io.tmpdir");
        File explicit = new File(injectorTemp, "explicit.properties").getAbsoluteFile();
        try {
            System.setProperty("java.io.tmpdir", targetTemp.getAbsolutePath());
            String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(
                explicit.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
            AgentOptions options = AgentOptions.parse("port=0,token=fixture,discovery64=" + encoded);
            if (!explicit.equals(options.discoveryFile)) {
                throw new AssertionError("agent option did not preserve the explicit discovery path");
            }
            Discovery.write(new Control("discovery-fixture"), 12345, "fixture-token", options.discoveryFile);
            if (Discovery.file(ProcessIds.current()).equals(explicit)) {
                throw new AssertionError("explicit path unexpectedly depends on target java.io.tmpdir");
            }
            Properties values = Discovery.read(explicit);
            if (!"fixture-token".equals(values.getProperty("token"))
                || !"12345".equals(values.getProperty("port"))) {
                throw new AssertionError("explicit discovery record was not readable");
            }
            if (!Discovery.directory().getName().equals(
                Discovery.DIRECTORY_PREFIX + System.getProperty("user.name").replaceAll("[^A-Za-z0-9._-]", "_"))) {
                throw new AssertionError("discovery directory is not per-user: " + Discovery.directory());
            }
            String shared = Base64.getUrlEncoder().withoutPadding().encodeToString(
                new File(new File(root, "mcrepl"), "shared.properties").getAbsolutePath()
                    .getBytes(StandardCharsets.UTF_8));
            try {
                AgentOptions.parse("discovery64=" + shared);
                throw new AssertionError("a discovery path outside a per-user directory was accepted");
            } catch (IllegalArgumentException expected) {
                // Rejected as intended.
            }
            System.out.println("PASS: explicit discovery path=" + explicit);
        } finally {
            if (previous == null) System.clearProperty("java.io.tmpdir");
            else System.setProperty("java.io.tmpdir", previous);
            Discovery.delete(explicit);
            deleteEmpty(injectorTemp);
            deleteEmpty(targetTemp);
            deleteEmpty(root);
        }
    }

    private static void deleteEmpty(File directory) {
        if (directory.isDirectory()) directory.delete();
    }
}
