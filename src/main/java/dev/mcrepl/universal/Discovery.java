package dev.mcrepl.universal;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

final class Discovery {
    static final String DIRECTORY_PREFIX = "mcrepl-";

    private Discovery() {}

    /**
     * One owner-only directory per OS user. java.io.tmpdir is shared on Linux, where a single
     * {@code mcrepl} directory created by one user would lock every other user out. The injector
     * and an unattached mod compute the same name; attach passes its path explicitly anyway.
     */
    static File directory() {
        String user = System.getProperty("user.name", "").replaceAll("[^A-Za-z0-9._-]", "_");
        return new File(System.getProperty("java.io.tmpdir"), DIRECTORY_PREFIX + user);
    }

    static File file(String pid) {
        return new File(directory(), pid + ".properties");
    }

    static boolean exists(String pid) {
        return file(pid).isFile();
    }

    static boolean exists(File file) {
        return file.isFile();
    }

    static List<String> recordedPids() {
        List<String> result = new ArrayList<String>();
        Path directory = directory().toPath();
        if (!Files.isDirectory(directory)) return result;
        try {
            DirectoryStream<Path> records = Files.newDirectoryStream(directory, "*.properties");
            try {
                for (Path record : records) {
                    String name = record.getFileName().toString();
                    String pid = name.substring(0, name.length() - ".properties".length());
                    if (!pid.matches("[0-9]+")) continue;
                    try {
                        Properties values = read(record.toFile());
                        if (pid.equals(values.getProperty("pid"))) result.add(pid);
                    } catch (IOException ignored) {}
                }
            } finally {
                records.close();
            }
        } catch (IOException ignored) {}
        Collections.sort(result);
        return result;
    }

    static void write(Control control, int port, String token, File file) throws IOException {
        file = file.getAbsoluteFile();
        File directory = file.getParentFile();
        Files.createDirectories(directory.toPath());
        ownerOnly(directory, true);

        Properties values = new Properties();
        values.setProperty("pid", ProcessIds.current());
        values.setProperty("host", "127.0.0.1");
        values.setProperty("port", Integer.toString(port));
        values.setProperty("token", token);
        values.setProperty("protocol", Integer.toString(Bootstrap.PROTOCOL));
        values.setProperty("version", Bootstrap.VERSION);
        values.setProperty("modes", join(control.activationModes()));

        Path temporary = Files.createTempFile(directory.toPath(), file.getName() + "-", ".tmp");
        ownerOnly(temporary.toFile(), false);
        OutputStream output = Files.newOutputStream(temporary);
        try {
            values.store(output, "mcREPL discovery; contains a bearer token");
        } finally {
            output.close();
        }
        ownerOnly(temporary.toFile(), false);
        try {
            try {
                Files.move(temporary, file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            ownerOnly(file, false);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static Properties read(String pid) throws IOException {
        return read(file(pid));
    }

    static Properties read(File file) throws IOException {
        Properties values = new Properties();
        FileInputStream input = new FileInputStream(file);
        try {
            values.load(input);
        } finally {
            input.close();
        }
        return values;
    }

    static void delete(File file) {
        if (file.exists() && !file.delete()) file.deleteOnExit();
    }

    private static void ownerOnly(File file, boolean directory) throws IOException {
        try {
            Set<PosixFilePermission> permissions = directory
                ? EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE)
                : EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            Files.setPosixFilePermissions(file.toPath(), permissions);
            return;
        } catch (UnsupportedOperationException nonPosix) {
            // Windows and other non-POSIX filesystems use the java.io owner-only fallback below.
        }
        AclFileAttributeView acl = Files.getFileAttributeView(file.toPath(), AclFileAttributeView.class);
        if (acl != null) {
            UserPrincipal owner = Files.getOwner(file.toPath());
            AclEntry ownerAccess = AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .build();
            acl.setAcl(Collections.singletonList(ownerAccess));
            return;
        }
        boolean restricted = file.setReadable(false, false)
            && file.setWritable(false, false)
            && file.setExecutable(false, false);
        boolean owner = file.setReadable(true, true) && file.setWritable(true, true);
        if (directory) owner = file.setExecutable(true, true) && owner;
        if (!restricted || !owner || !file.canRead() || !file.canWrite()
            || (directory && !file.canExecute())) {
            throw new IOException("cannot enforce owner-only permissions on " + file);
        }
    }

    private static String join(Iterable<String> values) {
        StringBuilder result = new StringBuilder();
        for (String value : values) {
            if (result.length() > 0) result.append(',');
            result.append(value);
        }
        return result.toString();
    }
}
