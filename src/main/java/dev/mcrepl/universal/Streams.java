package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Reads whole streams into memory; callers close the stream. */
final class Streams {
    private Streams() {}

    static byte[] readAll(InputStream input) throws IOException {
        return readAll(input, Integer.MAX_VALUE, "stream");
    }

    /** Fails once {@code label} turns out to be longer than {@code maximum} bytes. */
    static byte[] readAll(InputStream input, long maximum, String label) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (output.size() > maximum - read) {
                throw new IOException(label + " exceeds " + maximum + " bytes");
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }
}
