package dev.mcrepl.universal;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

final class AgentOptions {
    final int port;
    final String token;
    final File discoveryFile;

    private AgentOptions(int port, String token, File discoveryFile) {
        this.port = port;
        this.token = token;
        this.discoveryFile = discoveryFile;
    }

    static AgentOptions parse(String arguments) {
        Map<String, String> values = new LinkedHashMap<String, String>();
        if (arguments != null && !arguments.trim().isEmpty()) {
            String[] entries = arguments.split(",");
            for (String entry : entries) {
                int equals = entry.indexOf('=');
                if (equals > 0) values.put(entry.substring(0, equals).trim(), entry.substring(equals + 1).trim());
            }
        }
        int port = 0;
        if (values.containsKey("port")) {
            try {
                port = Integer.parseInt(values.get("port"));
            } catch (NumberFormatException badPort) {
                throw new IllegalArgumentException("invalid port: " + values.get("port"), badPort);
            }
        }
        if (port < 0 || port > 65535) throw new IllegalArgumentException("port outside 0..65535: " + port);
        File discoveryFile = null;
        String encodedDiscovery = values.get("discovery64");
        if (encodedDiscovery != null && !encodedDiscovery.isEmpty()) {
            try {
                String path = new String(Base64.getUrlDecoder().decode(encodedDiscovery), StandardCharsets.UTF_8);
                discoveryFile = new File(path).getAbsoluteFile();
            } catch (IllegalArgumentException badEncoding) {
                throw new IllegalArgumentException("invalid discovery64 path", badEncoding);
            }
            File parent = discoveryFile.getParentFile();
            if (parent == null || !parent.getName().startsWith(Discovery.DIRECTORY_PREFIX)) {
                throw new IllegalArgumentException("explicit discovery file must be inside a dedicated "
                    + Discovery.DIRECTORY_PREFIX + "<user> directory");
            }
        }
        return new AgentOptions(port, values.get("token"), discoveryFile);
    }

    /** A fresh bearer token for one service, chosen by the injector or by a service started without one. */
    static String randomToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Digests.hex(bytes);
    }
}
