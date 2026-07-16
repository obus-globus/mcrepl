package dev.mcrepl.universal;

import java.util.LinkedHashMap;
import java.util.Map;

final class AgentOptions {
    final int port;
    final String token;

    private AgentOptions(int port, String token) {
        this.port = port;
        this.token = token;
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
        return new AgentOptions(port, values.get("token"));
    }
}

