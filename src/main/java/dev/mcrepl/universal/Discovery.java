package dev.mcrepl.universal;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Properties;

final class Discovery {
    private static final String DIRECTORY = "mcrepl";
    private static final String LEGACY_DIRECTORY = "universal-mcrepl-spike";

    private Discovery() {}

    static File file(String pid) {
        return new File(new File(System.getProperty("java.io.tmpdir"), DIRECTORY), pid + ".properties");
    }

    static boolean exists(String pid) {
        return file(pid).isFile() || legacyFile(pid).isFile();
    }

    static File readableFile(String pid) {
        File current = file(pid);
        return current.isFile() ? current : legacyFile(pid);
    }

    static void write(Control control, int port, String token) throws IOException {
        File file = file(ProcessIds.current());
        File directory = file.getParentFile();
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("cannot create discovery directory " + directory);
        }

        Properties values = new Properties();
        values.setProperty("pid", ProcessIds.current());
        values.setProperty("host", "127.0.0.1");
        values.setProperty("port", Integer.toString(port));
        values.setProperty("token", token);
        values.setProperty("protocol", "1");
        values.setProperty("version", Bootstrap.VERSION);
        values.setProperty("modes", join(control.activationModes()));

        File temporary = new File(directory, file.getName() + ".tmp");
        FileOutputStream output = new FileOutputStream(temporary);
        try {
            values.store(output, "mcREPL discovery; contains a bearer token");
        } finally {
            output.close();
        }
        ownerOnly(temporary);
        if (file.exists() && !file.delete()) throw new IOException("cannot replace discovery file " + file);
        if (!temporary.renameTo(file)) throw new IOException("cannot move discovery file into place: " + file);
        ownerOnly(file);
    }

    static Properties read(String pid) throws IOException {
        File file = readableFile(pid);
        Properties values = new Properties();
        FileInputStream input = new FileInputStream(file);
        try {
            values.load(input);
        } finally {
            input.close();
        }
        return values;
    }

    static void delete() {
        File file = file(ProcessIds.current());
        if (file.exists() && !file.delete()) file.deleteOnExit();
        File legacy = legacyFile(ProcessIds.current());
        if (legacy.exists() && !legacy.delete()) legacy.deleteOnExit();
    }

    private static File legacyFile(String pid) {
        return new File(new File(System.getProperty("java.io.tmpdir"), LEGACY_DIRECTORY), pid + ".properties");
    }

    private static void ownerOnly(File file) {
        file.setReadable(false, false);
        file.setWritable(false, false);
        file.setExecutable(false, false);
        file.setReadable(true, true);
        file.setWritable(true, true);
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
