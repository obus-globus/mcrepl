package dev.mcrepl.universal;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Proves path-backed snapshots do not mirror jars and detect stale classpath inputs. */
public final class AttachedTargetSnapshotFixture {
    private AttachedTargetSnapshotFixture() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) throw new IllegalArgumentException("expected fixture directory");
        File root = new File(arguments[0], "attached-target-snapshot").getCanonicalFile();
        delete(root);
        Files.createDirectories(root.toPath());
        try {
            File first = jar(root, "first.jar", "duplicate/Type.class", "first");
            File second = jar(root, "second.jar", "duplicate/Type.class", "second");
            File user = jar(root, "user.jar", "mod/api/Public.class", "user");
            File cacheRoot = new File(root, "cache");
            ArtifactCache cache = new ArtifactCache(cacheRoot);
            Map<String, Object> info = info(first, second);

            AttachedTargetSnapshot.Snapshot snapshot = AttachedTargetSnapshot.capture(
                info, Arrays.asList(user), cache);
            check(snapshot.reusedEntries == 0, "first capture hashes every entry");
            AttachedTargetSnapshot.Snapshot repeated = AttachedTargetSnapshot.capture(
                info, Arrays.asList(user), cache);
            check(snapshot.abiKey.equals(repeated.abiKey), "unchanged snapshot key is deterministic");
            check(repeated.reusedEntries == 3, "unchanged jars reuse their recorded hashes");
            check(repeated.file.equals(snapshot.file), "snapshot record is found by identity and paths");
            check(snapshot.targetClasspath.equals(Arrays.asList(first, second)), "target order retained");
            check(snapshot.userClasspath.equals(Arrays.asList(user)), "user classpath retained");
            check(snapshot.file.isFile(), "snapshot JSON exists");
            check(!snapshot.skippedOrigins.isEmpty(), "non-addressable origin is reported");
            File[] objects = new File(cacheRoot, "objects").listFiles();
            check(objects != null && objects.length == 0, "path-backed jars were not mirrored into objects");

            CompileClasspath.validateUserClasspath(snapshot.targetClasspath, snapshot.userClasspath);
            expectFailure(new CheckedRunnable() {
                @Override
                public void run() throws Exception {
                    CompileClasspath.validate(Arrays.asList(first, second));
                }
            }, "conflicting compile class");

            check(second.setLastModified(second.lastModified() + 2_000L), "touch target jar");
            AttachedTargetSnapshot.Snapshot touched = AttachedTargetSnapshot.capture(
                info, Arrays.asList(user), cache);
            check(touched.reusedEntries == 2, "an entry with a new mtime is hashed again");
            check(touched.abiKey.equals(snapshot.abiKey), "mtime alone does not change the ABI key");

            jar(root, "user.jar", "mod/api/Public.class", "changed");
            AttachedTargetSnapshot.Snapshot changed = AttachedTargetSnapshot.capture(
                info, Arrays.asList(user), cache);
            check(!changed.abiKey.equals(snapshot.abiKey), "changed user jar changes the ABI key");
            System.out.println("Attached target snapshot fixture passed: key=" + snapshot.abiKey);
        } finally {
            delete(root);
        }
    }

    private static Map<String, Object> info(File first, File second) {
        List<Object> origins = new ArrayList<Object>();
        origins.add(origin("file", first, true));
        origins.add(origin("file", second, true));
        Map<String, Object> virtual = new LinkedHashMap<String, Object>();
        virtual.put("kind", "virtual");
        virtual.put("identifier", "union:/fixture");
        virtual.put("materialized", Boolean.FALSE);
        origins.add(virtual);
        Map<String, Object> target = new LinkedHashMap<String, Object>();
        target.put("minecraftVersion", "1.7.10");
        target.put("minecraftVersionConfidence", "authoritative");
        target.put("loader", "forge");
        target.put("loaderVersion", "10.13.4.1614");
        target.put("distributionSide", "client");
        target.put("runtimeNamespace", "forge-srg:1.7.10");
        target.put("compileOrigins", origins);
        Map<String, Object> info = new LinkedHashMap<String, Object>();
        info.put("javaFeature", Integer.valueOf(8));
        info.put("target", target);
        return info;
    }

    private static Map<String, Object> origin(String kind, File file, boolean materialized) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("kind", kind);
        result.put("identifier", file.getPath());
        result.put("path", file.getPath());
        result.put("materialized", Boolean.valueOf(materialized));
        return result;
    }

    private static File jar(File root, String name, String entryName, String value) throws Exception {
        File file = new File(root, name);
        ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file));
        try {
            zip.putNextEntry(new ZipEntry(entryName));
            zip.write(value.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } finally {
            zip.close();
        }
        return file.getCanonicalFile();
    }

    private static void expectFailure(CheckedRunnable action, String text) throws Exception {
        try {
            action.run();
            throw new AssertionError("expected failure containing " + text);
        } catch (IllegalArgumentException expected) {
            check(String.valueOf(expected.getMessage()).contains(text),
                "failure contains " + text + ": " + expected.getMessage());
        }
    }

    private static void delete(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        if (!file.delete()) file.deleteOnExit();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
