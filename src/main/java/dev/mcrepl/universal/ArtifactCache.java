package dev.mcrepl.universal;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Content-addressed, hash-verifying cache used by mapping artifact providers. */
final class ArtifactCache {
    static final long MAX_METADATA_BYTES = 32L * 1024L * 1024L;
    static final long MAX_ARTIFACT_BYTES = 1024L * 1024L * 1024L;
    /** Game and library JARs are verified by several providers per resolution; hash each once. */
    private static final Map<String, FileDigest> DIGESTS = new ConcurrentHashMap<String, FileDigest>();

    private final File root;
    private final File objects;
    private final File refs;
    private final File locks;
    private final File temporary;

    ArtifactCache(File supplied) throws IOException {
        root = supplied.getCanonicalFile();
        rejectUnsafeExistingPath(root.toPath());
        objects = child("objects");
        refs = child("refs");
        locks = child("locks");
        temporary = child("tmp");
        makePrivate(root);
        makePrivate(objects);
        makePrivate(refs);
        makePrivate(locks);
        makePrivate(temporary);
    }

    static File defaultRoot() {
        String override = System.getProperty("mcrepl.cache");
        if (override != null && !override.trim().isEmpty()) return new File(override.trim());
        String local = System.getenv("LOCALAPPDATA");
        if (local != null && !local.isEmpty()) return new File(local, "mcrepl/cache");
        String xdg = System.getenv("XDG_CACHE_HOME");
        if (xdg != null && !xdg.isEmpty()) return new File(xdg, "mcrepl");
        return new File(new File(System.getProperty("user.home", "."), ".cache"), "mcrepl");
    }

    File root() {
        return root;
    }

    Resolved fetch(
        String provider,
        String logicalId,
        URL url,
        String expectedAlgorithm,
        String expectedHash,
        long maximumBytes,
        boolean offline,
        boolean refresh) throws Exception {
        requireHttps(url);
        String refKey = sha256(provider + '\n' + logicalId);
        File ref = new File(new File(refs, safe(provider)), refKey + ".properties");
        File lockFile = new File(locks, refKey + ".lock");
        return locked(lockFile, new LockedOperation<Resolved>() {
            @Override
            public Resolved run() throws Exception {
                if (!refresh && ref.isFile()) {
                    Resolved cached = readRef(ref, expectedAlgorithm, expectedHash);
                    if (cached != null) return cached;
                }
                if (offline) {
                    throw new IOException(
                        "artifact is absent from or failed verification in the cache (offline): " + logicalId);
                }
                Download download = download(url, maximumBytes, expectedAlgorithm, expectedHash);
                try {
                    File object = publishObject(download.temporary, download.sha256, download.size);
                    Properties properties = new Properties();
                    properties.setProperty("provider", provider);
                    properties.setProperty("logicalId", logicalId);
                    properties.setProperty("url", download.url.toExternalForm());
                    properties.setProperty("sha256", download.sha256);
                    properties.setProperty("size", Long.toString(download.size));
                    if (expectedAlgorithm != null) {
                        properties.setProperty("upstreamAlgorithm", expectedAlgorithm.toUpperCase(Locale.ROOT));
                        properties.setProperty("upstreamHash", expectedHash.toLowerCase(Locale.ROOT));
                    }
                    writeProperties(ref, properties);
                    return new Resolved(object, download.sha256);
                } finally {
                    Files.deleteIfExists(download.temporary.toPath());
                }
            }
        });
    }

    File prepared(String logicalKey, PreparedBuilder builder) throws Exception {
        String key = sha256(logicalKey);
        File directory = child("prepared");
        makePrivate(directory);
        File output = new File(directory, key + ".jar");
        File metadata = new File(directory, key + ".properties");
        File lockFile = new File(locks, "prepared-" + key + ".lock");
        return locked(lockFile, new LockedOperation<File>() {
            @Override
            public File run() throws Exception {
                if (output.isFile() && metadata.isFile()) {
                    Properties properties = loadProperties(metadata);
                    if (key.equals(properties.getProperty("inputKeySha256"))) {
                        String expectedHash = properties.getProperty("sha256");
                        long expectedSize = parseSize(properties.getProperty("size"));
                        if (lowerHex(expectedHash, 64) && expectedSize >= 0L) {
                            try {
                                verifyFile(output, "SHA-256", expectedHash, expectedSize);
                                return output;
                            } catch (IOException corrupted) {
                                // Regenerate below from the still-verified immutable inputs.
                            }
                        }
                    }
                }
                makeWritableAndDelete(output);
                makeWritableAndDelete(metadata);
                File temp = File.createTempFile(output.getName() + '-', ".tmp", directory);
                boolean published = false;
                try {
                    builder.build(temp);
                    if (!temp.isFile() || temp.length() == 0L) {
                        throw new IOException("prepared artifact builder produced no data");
                    }
                    long size = temp.length();
                    String hash = digest(temp, "SHA-256");
                    atomicMove(temp.toPath(), output.toPath());
                    Properties properties = new Properties();
                    properties.setProperty("inputKeySha256", key);
                    properties.setProperty("sha256", hash);
                    properties.setProperty("size", Long.toString(size));
                    writeProperties(metadata, properties);
                    output.setReadOnly();
                    metadata.setReadOnly();
                    published = true;
                    return output;
                } finally {
                    if (!published) Files.deleteIfExists(temp.toPath());
                }
            }
        });
    }

    File importStream(InputStream input, long maximumBytes) throws Exception {
        File temp = File.createTempFile("import-", ".tmp", temporary);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long size = copy(input, temp, maximumBytes, digest, null);
            return publishObject(temp, hex(digest.digest()), size);
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }

    /**
     * Moves verified bytes to their content address. Distinct refs can share one object, so this
     * takes the object's own lock and replaces an existing object that no longer verifies.
     */
    private File publishObject(final File verified, final String hash, final long size) throws Exception {
        final File object = new File(objects, hash);
        return locked(new File(locks, "object-" + hash + ".lock"), new LockedOperation<File>() {
            @Override
            public File run() throws Exception {
                if (object.isFile()) {
                    try {
                        verifyFile(object, "SHA-256", hash, size);
                        return object;
                    } catch (IOException corrupted) {
                        makeWritableAndDelete(object);
                    }
                }
                atomicMove(verified.toPath(), object.toPath());
                object.setReadOnly();
                return object;
            }
        });
    }

    /** SHA-256 of a file, memoized per process by canonical path, size, and modification time. */
    static String sha256(File file) throws Exception {
        return digest(file, "SHA-256");
    }

    private Resolved readRef(File ref, String expectedAlgorithm, String expectedHash) throws Exception {
        Properties properties = loadProperties(ref);
        String hash = properties.getProperty("sha256");
        long size = parseSize(properties.getProperty("size"));
        if (!lowerHex(hash, 64) || size < 0L) return null;
        if (expectedAlgorithm != null) {
            if (!expectedAlgorithm.equalsIgnoreCase(properties.getProperty("upstreamAlgorithm"))
                || !expectedHash.equalsIgnoreCase(properties.getProperty("upstreamHash"))) return null;
        }
        File object = new File(objects, hash);
        if (!object.isFile()) return null;
        try {
            verifyFile(object, "SHA-256", hash, size);
        } catch (IOException corrupted) {
            // A fresh download republishes the object over the corrupted bytes.
            return null;
        }
        // An object whose bytes do not carry the pinned upstream hash is a repointed ref, not a
        // cache miss; never silently replace it.
        if (expectedAlgorithm != null) verifyFile(object, expectedAlgorithm, expectedHash, size);
        return new Resolved(object, hash);
    }

    private Download download(
        URL supplied,
        long maximumBytes,
        String expectedAlgorithm,
        String expectedHash) throws Exception {
        URL current = supplied;
        for (int redirects = 0; redirects <= 5; redirects++) {
            requireHttps(current);
            HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15_000);
            connection.setReadTimeout(45_000);
            connection.setRequestProperty("User-Agent", "mcREPL/0.2 artifact-provider");
            int status = connection.getResponseCode();
            if (status >= 300 && status < 400) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null) throw new IOException("redirect has no Location: " + current);
                current = new URL(current, location);
                continue;
            }
            if (status != HttpURLConnection.HTTP_OK) {
                connection.disconnect();
                throw new IOException("HTTP " + status + " downloading " + current);
            }
            long declared = connection.getContentLengthLong();
            if (declared > maximumBytes) {
                connection.disconnect();
                throw new IOException("download exceeds " + maximumBytes + " bytes: " + current);
            }
            File temp = File.createTempFile("download-", ".tmp", temporary);
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            MessageDigest upstream = expectedAlgorithm == null
                ? null : MessageDigest.getInstance(expectedAlgorithm);
            try {
                InputStream input = new BufferedInputStream(connection.getInputStream());
                long size;
                try {
                    size = copy(input, temp, maximumBytes, sha256, upstream);
                } finally {
                    input.close();
                }
                if (declared >= 0L && declared != size) {
                    throw new IOException("download length is " + size + ", expected " + declared);
                }
                if (upstream != null) {
                    String observed = hex(upstream.digest());
                    if (!observed.equalsIgnoreCase(expectedHash)) {
                        throw new IOException(expectedAlgorithm + " is " + observed + ", expected " + expectedHash);
                    }
                }
                return new Download(temp, current, size, hex(sha256.digest()));
            } catch (Throwable failure) {
                Files.deleteIfExists(temp.toPath());
                throw failure;
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("too many HTTPS redirects downloading " + supplied);
    }

    private static long copy(
        InputStream input,
        File output,
        long maximumBytes,
        MessageDigest first,
        MessageDigest second) throws IOException {
        BufferedOutputStream target = new BufferedOutputStream(new FileOutputStream(output));
        try {
            byte[] buffer = new byte[64 * 1024];
            long size = 0L;
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (size > maximumBytes - read) throw new IOException("artifact exceeds " + maximumBytes + " bytes");
                target.write(buffer, 0, read);
                first.update(buffer, 0, read);
                if (second != null) second.update(buffer, 0, read);
                size += read;
            }
            return size;
        } finally {
            target.close();
        }
    }

    private static void verifyFile(File file, String algorithm, String expected, long size) throws Exception {
        if (file.length() != size) throw new IOException("cached artifact size changed: " + file);
        String observed = digest(file, algorithm);
        if (!observed.equalsIgnoreCase(expected)) {
            throw new IOException("cached artifact " + algorithm + " changed: " + file);
        }
    }

    private static String digest(File file, String algorithm) throws Exception {
        String key = algorithm + '\n' + file.getCanonicalPath();
        long size = file.length();
        long modified = file.lastModified();
        FileDigest known = DIGESTS.get(key);
        if (known != null && known.size == size && known.modified == modified) return known.hex;
        MessageDigest digest = MessageDigest.getInstance(algorithm);
        InputStream input = new BufferedInputStream(new FileInputStream(file));
        try {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) digest.update(buffer, 0, read);
        } finally {
            input.close();
        }
        String result = hex(digest.digest());
        DIGESTS.put(key, new FileDigest(size, modified, result));
        return result;
    }

    private void writeProperties(File output, Properties properties) throws IOException {
        File parent = output.getParentFile();
        makePrivate(parent);
        File temp = File.createTempFile(output.getName() + '-', ".tmp", temporary);
        boolean published = false;
        try {
            BufferedOutputStream stream = new BufferedOutputStream(new FileOutputStream(temp));
            try {
                properties.store(stream, "mcREPL verified artifact reference");
            } finally {
                stream.close();
            }
            atomicMove(temp.toPath(), output.toPath());
            published = true;
        } finally {
            if (!published) Files.deleteIfExists(temp.toPath());
        }
    }

    private static Properties loadProperties(File file) throws IOException {
        Properties result = new Properties();
        InputStream input = new FileInputStream(file);
        try {
            result.load(input);
        } finally {
            input.close();
        }
        return result;
    }

    private static long parseSize(String value) {
        if (value == null) return -1L;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            return -1L;
        }
    }

    private static void makeWritableAndDelete(File file) throws IOException {
        if (!file.exists()) return;
        file.setWritable(true);
        Files.delete(file.toPath());
    }

    private File child(String name) throws IOException {
        File result = new File(root, name).getCanonicalFile();
        if (!result.toPath().startsWith(root.toPath())) throw new IOException("cache path escapes root");
        rejectUnsafeExistingPath(result.toPath());
        return result;
    }

    private static void rejectUnsafeExistingPath(Path path) throws IOException {
        Path absolute = path.toAbsolutePath();
        Path existing = absolute;
        while (existing != null && !Files.exists(existing)) existing = existing.getParent();
        if (existing != null && Files.isSymbolicLink(existing)) {
            throw new IOException("cache path traverses symbolic link: " + existing);
        }
    }

    private static void makePrivate(File directory) throws IOException {
        Files.createDirectories(directory.toPath());
        try {
            Set<PosixFilePermission> permissions = EnumSet.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE);
            Files.setPosixFilePermissions(directory.toPath(), permissions);
        } catch (UnsupportedOperationException ignored) {
            // Windows ACL inheritance is retained; files are still private to the selected user cache root.
        }
    }

    private static void atomicMove(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.FileAlreadyExistsException raced) {
            Files.deleteIfExists(source);
        } catch (java.nio.file.NoSuchFileException ambiguousWindowsMove) {
            if (!Files.isRegularFile(target)) throw ambiguousWindowsMove;
        }
    }

    private static void requireHttps(URL url) throws IOException {
        if (!"https".equalsIgnoreCase(url.getProtocol())) {
            throw new IOException("artifact URL must use HTTPS: " + url);
        }
    }

    private static String safe(String value) {
        String sanitized = value.replaceAll("[^A-Za-z0-9._-]", "_");
        return sanitized.isEmpty() ? "provider" : sanitized;
    }

    private static String sha256(String value) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static boolean lowerHex(String value, int length) {
        return value != null && value.length() == length && value.matches("[0-9a-f]+$");
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format("%02x", value & 0xff));
        return result.toString();
    }

    private static <T> T locked(File supplied, LockedOperation<T> operation) throws Exception {
        File parent = supplied.getParentFile();
        Files.createDirectories(parent.toPath());
        java.io.RandomAccessFile access = new java.io.RandomAccessFile(supplied, "rw");
        try {
            FileChannel channel = access.getChannel();
            try {
                FileLock lock = channel.lock();
                try {
                    return operation.run();
                } finally {
                    lock.release();
                }
            } finally {
                channel.close();
            }
        } finally {
            access.close();
        }
    }

    interface PreparedBuilder {
        void build(File output) throws Exception;
    }

    private interface LockedOperation<T> {
        T run() throws Exception;
    }

    static final class Resolved {
        final File file;
        final String sha256;

        Resolved(File file, String sha256) {
            this.file = file;
            this.sha256 = sha256;
        }
    }

    private static final class FileDigest {
        final long size;
        final long modified;
        final String hex;

        FileDigest(long size, long modified, String hex) {
            this.size = size;
            this.modified = modified;
            this.hex = hex;
        }
    }

    private static final class Download {
        final File temporary;
        final URL url;
        final long size;
        final String sha256;

        Download(File temporary, URL url, long size, String sha256) {
            this.temporary = temporary;
            this.url = url;
            this.size = size;
            this.sha256 = sha256;
        }
    }
}
