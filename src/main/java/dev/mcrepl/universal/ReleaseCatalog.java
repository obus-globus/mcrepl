package dev.mcrepl.universal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Finite built-in catalog used by launchless universal checks and builds. */
final class ReleaseCatalog {
    private static final String RELEASES = "META-INF/mcrepl/stable-minecraft-releases.txt";
    private static final String NEOFORGE_RELEASES = "META-INF/mcrepl/neoforge-stable-releases.txt";
    private static final String CATALOG_FORMAT = "builtin-release-v1";

    final String identity;
    final List<Target> targets;

    private ReleaseCatalog(String identity, List<Target> targets) {
        this.identity = identity;
        this.targets = Collections.unmodifiableList(new ArrayList<Target>(targets));
    }

    static ReleaseCatalog load() throws Exception {
        List<Target> result = new ArrayList<Target>();
        for (String version : stableVersions()) {
            addTarget(result, version, "vanilla", null, null);
        }
        addProfiles(result, FabricProvider.catalogProfiles());
        addProfiles(result, LegacyFabricProvider.catalogProfiles());
        addProfiles(result, ForgeProvider.catalogProfiles());
        addNeoForgeProfiles(result);
        Collections.sort(result, new Comparator<Target>() {
            @Override
            public int compare(Target left, Target right) {
                int version = compareVersions(left.minecraftVersion, right.minecraftVersion);
                if (version != 0) return version;
                int loader = left.loader.compareTo(right.loader);
                if (loader != 0) return loader;
                int side = left.side.compareTo(right.side);
                return side != 0 ? side : left.runtimeNamespace.compareTo(right.runtimeNamespace);
            }
        });
        Set<String> selectors = new LinkedHashSet<String>();
        List<Object> identityRows = new ArrayList<Object>();
        for (Target target : result) {
            if (!selectors.add(target.selector())) {
                throw new IllegalStateException("duplicate release-catalog target " + target.selector());
            }
            identityRows.add(target.identityRow());
        }
        if (result.isEmpty()) throw new IllegalStateException("release catalog is empty");
        String identity = CATALOG_FORMAT + ':' + sha256(
            Json.encode(identityRows).getBytes(StandardCharsets.UTF_8));
        return new ReleaseCatalog(identity, result);
    }

    List<Target> matching(UniversalSource.Descriptor descriptor) {
        List<Target> result = new ArrayList<Target>();
        for (Target target : targets) {
            if (descriptor.targets.matches(target.sourceTarget())) result.add(target);
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException(
                "@ReplTarget selects no stable release/loader/side combination in catalog " + identity);
        }
        return result;
    }

    private static void addProfiles(List<Target> targets, List<Map<String, Object>> profiles) {
        for (Map<String, Object> profile : profiles) {
            addTarget(
                targets,
                string(profile.get("minecraftVersion"), "profile Minecraft version"),
                string(profile.get("loader"), "profile loader"),
                nullable(profile.containsKey("loaderVersion")
                    ? profile.get("loaderVersion") : profile.get("certifiedLoaderVersion")),
                profile);
        }
    }

    private static void addNeoForgeProfiles(List<Target> targets) throws IOException {
        Map<String, Map<String, Object>> pinned = new LinkedHashMap<String, Map<String, Object>>();
        for (Map<String, Object> profile : NeoForgeProvider.catalogProfiles()) {
            pinned.put(string(profile.get("minecraftVersion"), "NeoForge profile version"), profile);
        }
        InputStream input = ReleaseCatalog.class.getClassLoader().getResourceAsStream(NEOFORGE_RELEASES);
        if (input == null) throw new IOException("built-in NeoForge release list is missing: " + NEOFORGE_RELEASES);
        Set<String> unique = new LinkedHashSet<String>();
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                String value = line.trim();
                if (value.isEmpty() || value.startsWith("#")) continue;
                String[] fields = value.split("\\s+", -1);
                if (fields.length != 2 || !fields[0].matches("[0-9]+(?:\\.[0-9]+)*")
                    || fields[1].isEmpty()) {
                    throw new IOException("invalid NeoForge release row in " + NEOFORGE_RELEASES + ": " + value);
                }
                if (!unique.add(fields[0])) throw new IOException("duplicate NeoForge release " + fields[0]);
                Map<String, Object> profile = pinned.get(fields[0]);
                if (profile == null) {
                    profile = new LinkedHashMap<String, Object>();
                    profile.put("loader", "neoforge");
                    profile.put("minecraftVersion", fields[0]);
                    profile.put("sourceNamespace", "mojmap");
                    profile.put("runtimeNamespace", "mojmap");
                    profile.put("mappingVersion", "identity");
                    profile.put("mappingFormat", "identity");
                }
                addTarget(targets, fields[0], "neoforge", fields[1], profile);
            }
        } finally {
            reader.close();
        }
        if (unique.isEmpty()) throw new IOException("built-in NeoForge release list is empty");
    }

    private static void addTarget(
        List<Target> targets,
        String version,
        String loader,
        String loaderVersion,
        Map<String, Object> profile) {
        targets.add(new Target(version, loader, "client", loaderVersion, profile));
        targets.add(new Target(version, loader, "server", loaderVersion, profile));
    }

    private static List<String> stableVersions() throws IOException {
        InputStream input = ReleaseCatalog.class.getClassLoader().getResourceAsStream(RELEASES);
        if (input == null) throw new IOException("built-in release list is missing: " + RELEASES);
        List<String> result = new ArrayList<String>();
        Set<String> unique = new LinkedHashSet<String>();
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                String value = line.trim();
                if (value.isEmpty() || value.startsWith("#")) continue;
                if (!value.matches("[0-9]+(?:\\.[0-9]+)*")) {
                    throw new IOException("invalid stable release in " + RELEASES + ": " + value);
                }
                if (!unique.add(value)) throw new IOException("duplicate stable release " + value);
                result.add(value);
            }
        } finally {
            reader.close();
        }
        if (result.isEmpty()) throw new IOException("built-in release list is empty: " + RELEASES);
        return result;
    }

    static int javaFeature(String version) {
        if (version.startsWith("26.")) return 25;
        String[] pieces = version.split("\\.");
        if (pieces.length < 2 || !"1".equals(pieces[0])) {
            throw new IllegalArgumentException("cannot determine Java level for Minecraft " + version);
        }
        int minor = Integer.parseInt(pieces[1]);
        int patch = pieces.length > 2 ? Integer.parseInt(pieces[2]) : 0;
        if (minor >= 21 || minor == 20 && patch >= 5) return 21;
        if (minor >= 18) return 17;
        if (minor == 17) return 16;
        return 8;
    }

    private static int compareVersions(String left, String right) {
        String[] leftParts = left.split("\\.");
        String[] rightParts = right.split("\\.");
        int length = Math.max(leftParts.length, rightParts.length);
        for (int index = 0; index < length; index++) {
            int leftValue = index < leftParts.length ? Integer.parseInt(leftParts[index]) : 0;
            int rightValue = index < rightParts.length ? Integer.parseInt(rightParts[index]) : 0;
            if (leftValue != rightValue) return leftValue < rightValue ? -1 : 1;
        }
        return 0;
    }

    private static String runtimeNamespace(
        String version,
        String loader,
        String side,
        Map<String, Object> profile) {
        if ("vanilla".equals(loader)) {
            return MojangProvider.runtimeNamespace(
                version, "server".equals(side) ? "dedicated-server" : "client");
        }
        String namespace = string(profile.get("runtimeNamespace"), "profile runtime namespace");
        if (namespace.startsWith("forge-") && namespace.indexOf(':') < 0) {
            return namespace + ':' + version;
        }
        return namespace;
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder result = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            result.append(String.format(Locale.ROOT, "%02x", Integer.valueOf(value & 0xff)));
        }
        return result.toString();
    }

    private static String string(Object value, String label) {
        String result = nullable(value);
        if (result == null || result.isEmpty()) throw new IllegalArgumentException(label + " is absent");
        return result;
    }

    private static String nullable(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static final class Target {
        final String minecraftVersion;
        final String loader;
        final String side;
        final String loaderVersion;
        final String runtimeNamespace;
        final String runtimeNamespaceRaw;
        final int javaFeature;
        final Map<String, Object> mappingProfile;

        Target(
            String minecraftVersion,
            String loader,
            String side,
            String loaderVersion,
            Map<String, Object> mappingProfile) {
            this.minecraftVersion = minecraftVersion;
            this.loader = loader;
            this.side = side;
            this.loaderVersion = loaderVersion;
            this.mappingProfile = mappingProfile == null
                ? Collections.<String, Object>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(mappingProfile));
            String catalogNamespace = runtimeNamespace(
                minecraftVersion, loader, side, this.mappingProfile);
            this.runtimeNamespaceRaw = catalogNamespace;
            this.runtimeNamespace = "official".equals(catalogNamespace) ? "mojmap" : catalogNamespace;
            this.javaFeature = javaFeature(minecraftVersion);
        }

        UniversalSource.Target sourceTarget() {
            return new UniversalSource.Target(minecraftVersion, loader, side);
        }

        Map<String, Object> targetInfo() {
            Map<String, Object> target = new LinkedHashMap<String, Object>();
            target.put("minecraftVersion", minecraftVersion);
            target.put("minecraftVersionConfidence", "authoritative");
            target.put("loader", loader);
            target.put("loaderVersion", effectiveLoaderVersion());
            target.put("runtimeNamespace", runtimeNamespace);
            target.put("runtimeNamespaceRaw", runtimeNamespaceRaw);
            target.put("distributionSide", "server".equals(side) ? "dedicated-server" : "client");
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("protocol", Integer.valueOf(Bootstrap.PROTOCOL));
            result.put("javaFeature", Integer.valueOf(javaFeature));
            result.put("target", target);
            return result;
        }

        Map<String, Object> provenance(String sourceMapping, Map<String, Object> resolved) {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("sourceMapping", sourceMapping);
            result.put("catalogLoaderVersion", loaderVersion);
            result.put("mappingProfile", resolved);
            return result;
        }

        String selector() {
            return minecraftVersion + '/' + loader + '/' + side + '/' + runtimeNamespace;
        }

        private Map<String, Object> identityRow() {
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("minecraftVersion", minecraftVersion);
            result.put("loader", loader);
            result.put("side", side);
            result.put("loaderVersion", loaderVersion);
            result.put("runtimeNamespace", runtimeNamespace);
            result.put("javaFeature", Integer.valueOf(javaFeature));
            return result;
        }

        private String effectiveLoaderVersion() {
            if (loaderVersion != null && !loaderVersion.isEmpty()) return loaderVersion;
            // Fabric providers require presence, not equality. This is catalog evidence rather than
            // a claim about the eventual target's installed loader patch version.
            return "release-catalog";
        }
    }
}
