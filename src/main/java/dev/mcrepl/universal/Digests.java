package dev.mcrepl.universal;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** SHA-256 and lowercase-hex helpers shared by the CLI, the build tools, and the target runtime. */
final class Digests {
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Digests() {}

    static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static String sha256(byte[] bytes) {
        return hex(newSha256().digest(bytes));
    }

    static String hex(byte[] bytes) {
        char[] result = new char[bytes.length * 2];
        for (int index = 0; index < bytes.length; index++) {
            result[index * 2] = HEX[(bytes[index] >> 4) & 0xf];
            result[index * 2 + 1] = HEX[bytes[index] & 0xf];
        }
        return new String(result);
    }
}
