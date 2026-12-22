package dev.mcrepl.universal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads the bundled release lists. Each line names one exact Minecraft release, followed by a
 * loader build in the lists that pin one; blank lines and lines starting with '#' are ignored.
 */
final class ReleaseList {
    private ReleaseList() {}

    /** Releases in file order; the value is the loader build, or empty when the list has none. */
    static Map<String, String> load(String resource, boolean loaderBuilds) {
        InputStream input = ReleaseList.class.getClassLoader().getResourceAsStream(resource);
        if (input == null) throw new IllegalStateException("built-in release list is missing: " + resource);
        Map<String, String> result = new LinkedHashMap<String, String>();
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    String value = line.trim();
                    if (value.isEmpty() || value.startsWith("#")) continue;
                    String[] fields = value.split("\\s+");
                    if (fields.length != (loaderBuilds ? 2 : 1)
                        || !fields[0].matches("[0-9]+(?:\\.[0-9]+)*")) {
                        throw new IllegalStateException("invalid release row in " + resource + ": " + value);
                    }
                    if (result.put(fields[0], loaderBuilds ? fields[1] : "") != null) {
                        throw new IllegalStateException("duplicate release in " + resource + ": " + fields[0]);
                    }
                }
            } finally {
                reader.close();
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        if (result.isEmpty()) throw new IllegalStateException("built-in release list is empty: " + resource);
        return Collections.unmodifiableMap(result);
    }
}
