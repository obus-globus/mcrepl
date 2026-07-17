package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.objectweb.asm.ClassReader;

/** Deterministic, bounded multi-class submission archives. */
final class SubmissionArchive {
    static final String CONTENT_TYPE = "application/vnd.mcrepl.classes+jar";
    static final int MAX_ARCHIVE_BYTES = 4 * 1024 * 1024;
    static final int MAX_EXPANDED_BYTES = 8 * 1024 * 1024;
    static final int MAX_CLASS_BYTES = 2 * 1024 * 1024;
    static final int MAX_CLASSES = 256;

    private static final int LOCAL_HEADER = 0x04034b50;
    private static final int CENTRAL_HEADER = 0x02014b50;
    private static final int END_HEADER = 0x06054b50;
    private static final int UTF8_FLAG = 1 << 11;

    private SubmissionArchive() {}

    static byte[] pack(Map<String, byte[]> classes) throws IOException {
        if (classes.isEmpty()) throw new IllegalArgumentException("submission has no classes");
        if (classes.size() > MAX_CLASSES) {
            throw new IllegalArgumentException("submission has more than " + MAX_CLASSES + " classes");
        }
        List<Map.Entry<String, byte[]>> entries = new ArrayList<Map.Entry<String, byte[]>>(classes.entrySet());
        Collections.sort(entries, new Comparator<Map.Entry<String, byte[]>>() {
            @Override
            public int compare(Map.Entry<String, byte[]> left, Map.Entry<String, byte[]> right) {
                return left.getKey().compareTo(right.getKey());
            }
        });

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8);
        try {
            for (Map.Entry<String, byte[]> entry : entries) {
                String internalName = binaryToInternal(entry.getKey());
                byte[] classBytes = entry.getValue();
                validateClass(internalName, classBytes, Integer.MAX_VALUE);
                CRC32 crc = new CRC32();
                crc.update(classBytes);
                ZipEntry zipEntry = new ZipEntry(internalName + ".class");
                zipEntry.setMethod(ZipEntry.STORED);
                zipEntry.setSize(classBytes.length);
                zipEntry.setCompressedSize(classBytes.length);
                zipEntry.setCrc(crc.getValue());
                zipEntry.setTime(315532800000L); // 1980-01-01, the stable DOS ZIP epoch.
                zip.putNextEntry(zipEntry);
                zip.write(classBytes);
                zip.closeEntry();
            }
        } finally {
            zip.close();
        }
        byte[] result = bytes.toByteArray();
        if (result.length > MAX_ARCHIVE_BYTES) {
            throw new IllegalArgumentException("submission archive exceeds " + MAX_ARCHIVE_BYTES + " bytes");
        }
        return result;
    }

    static Decoded decode(byte[] archive, int maximumJavaFeature) {
        if (archive.length > MAX_ARCHIVE_BYTES) {
            throw new IllegalArgumentException("submission archive exceeds " + MAX_ARCHIVE_BYTES + " bytes");
        }
        if (archive.length < 22) throw new IllegalArgumentException("submission archive is truncated");

        int endOffset = archive.length - 22;
        if (u32(archive, endOffset) != END_HEADER) {
            throw new IllegalArgumentException("submission must be a deterministic ZIP with no comment");
        }
        if (u16(archive, endOffset + 4) != 0 || u16(archive, endOffset + 6) != 0) {
            throw new IllegalArgumentException("multi-disk ZIP submissions are unsupported");
        }
        int diskEntries = u16(archive, endOffset + 8);
        int totalEntries = u16(archive, endOffset + 10);
        long centralSizeLong = u32(archive, endOffset + 12);
        long centralOffsetLong = u32(archive, endOffset + 16);
        if (u16(archive, endOffset + 20) != 0 || diskEntries != totalEntries) {
            throw new IllegalArgumentException("ZIP comments and split central directories are unsupported");
        }
        if (totalEntries == 0 || totalEntries > MAX_CLASSES) {
            throw new IllegalArgumentException("submission class count is outside 1.." + MAX_CLASSES);
        }
        int centralOffset = checkedInt(centralOffsetLong, "central directory offset");
        int centralSize = checkedInt(centralSizeLong, "central directory size");
        if (centralOffset < 0 || centralSize < 0 || centralOffset + centralSize != endOffset) {
            throw new IllegalArgumentException("invalid ZIP central directory bounds");
        }

        List<LocalEntry> localEntries = readLocalEntries(archive, centralOffset, totalEntries, maximumJavaFeature);
        validateCentralDirectory(archive, centralOffset, centralSize, localEntries);
        Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
        int maximumMajor = 0;
        for (LocalEntry entry : localEntries) {
            String binaryName = entry.internalName.replace('/', '.');
            if (classes.put(binaryName, entry.bytes) != null) {
                throw new IllegalArgumentException("duplicate class " + binaryName);
            }
            maximumMajor = Math.max(maximumMajor, classMajor(entry.bytes));
        }
        return new Decoded(classes, maximumMajor);
    }

    static Decoded single(String binaryName, byte[] classBytes, int maximumJavaFeature) {
        String internalName = binaryToInternal(binaryName);
        validateClass(internalName, classBytes, maximumJavaFeature);
        Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
        classes.put(binaryName, classBytes.clone());
        return new Decoded(classes, classMajor(classBytes));
    }

    private static List<LocalEntry> readLocalEntries(
        byte[] archive,
        int centralOffset,
        int expectedEntries,
        int maximumJavaFeature) {
        List<LocalEntry> entries = new ArrayList<LocalEntry>();
        int offset = 0;
        int expanded = 0;
        while (offset < centralOffset) {
            int headerOffset = offset;
            require(archive, offset, 30, "local ZIP header");
            if (u32(archive, offset) != LOCAL_HEADER) {
                throw new IllegalArgumentException("invalid local ZIP header at offset " + offset);
            }
            int flags = u16(archive, offset + 6);
            int method = u16(archive, offset + 8);
            long crc = u32(archive, offset + 14);
            long compressedLong = u32(archive, offset + 18);
            long expandedLong = u32(archive, offset + 22);
            int nameLength = u16(archive, offset + 26);
            int extraLength = u16(archive, offset + 28);
            if ((flags & ~UTF8_FLAG) != 0 || method != ZipEntry.STORED) {
                throw new IllegalArgumentException("submission entries must be stored without ZIP features");
            }
            int compressed = checkedInt(compressedLong, "compressed entry size");
            int entryExpanded = checkedInt(expandedLong, "expanded entry size");
            if (compressed != entryExpanded || entryExpanded > MAX_CLASS_BYTES) {
                throw new IllegalArgumentException("invalid or oversized stored class entry");
            }
            require(archive, offset + 30, nameLength + extraLength + compressed, "ZIP entry");
            String name = asciiName(archive, offset + 30, nameLength);
            if (extraLength != 0) throw new IllegalArgumentException("ZIP extra fields are unsupported: " + name);
            byte[] classBytes = Arrays.copyOfRange(
                archive,
                offset + 30 + nameLength,
                offset + 30 + nameLength + compressed);
            CRC32 actualCrc = new CRC32();
            actualCrc.update(classBytes);
            if (actualCrc.getValue() != crc) throw new IllegalArgumentException("CRC mismatch for " + name);
            String internalName = classEntryName(name);
            validateClass(internalName, classBytes, maximumJavaFeature);
            expanded += entryExpanded;
            if (expanded > MAX_EXPANDED_BYTES) {
                throw new IllegalArgumentException("expanded submission exceeds " + MAX_EXPANDED_BYTES + " bytes");
            }
            entries.add(new LocalEntry(
                headerOffset, flags, method, crc, compressed, entryExpanded, name, internalName, classBytes));
            if (entries.size() > MAX_CLASSES) throw new IllegalArgumentException("too many submission classes");
            offset += 30 + nameLength + extraLength + compressed;
        }
        if (offset != centralOffset || entries.size() != expectedEntries) {
            throw new IllegalArgumentException("local and central ZIP entry counts differ");
        }
        return entries;
    }

    private static void validateCentralDirectory(
        byte[] archive,
        int centralOffset,
        int centralSize,
        List<LocalEntry> localEntries) {
        int offset = centralOffset;
        for (int index = 0; index < localEntries.size(); index++) {
            LocalEntry local = localEntries.get(index);
            require(archive, offset, 46, "central ZIP header");
            if (u32(archive, offset) != CENTRAL_HEADER) {
                throw new IllegalArgumentException("invalid central ZIP header at offset " + offset);
            }
            int flags = u16(archive, offset + 8);
            int method = u16(archive, offset + 10);
            long crc = u32(archive, offset + 16);
            long compressed = u32(archive, offset + 20);
            long expanded = u32(archive, offset + 24);
            int nameLength = u16(archive, offset + 28);
            int extraLength = u16(archive, offset + 30);
            int commentLength = u16(archive, offset + 32);
            int disk = u16(archive, offset + 34);
            long localOffset = u32(archive, offset + 42);
            require(archive, offset + 46, nameLength + extraLength + commentLength, "central ZIP entry");
            String name = asciiName(archive, offset + 46, nameLength);
            if (flags != local.flags || method != local.method || crc != local.crc
                || compressed != local.compressedSize || expanded != local.expandedSize
                || localOffset != local.headerOffset || !name.equals(local.name)
                || extraLength != 0 || commentLength != 0 || disk != 0) {
                throw new IllegalArgumentException("central/local ZIP metadata mismatch for " + name);
            }
            offset += 46 + nameLength + extraLength + commentLength;
        }
        if (offset != centralOffset + centralSize) {
            throw new IllegalArgumentException("central ZIP directory size mismatch");
        }
    }

    private static void validateClass(String expectedInternalName, byte[] classBytes, int maximumJavaFeature) {
        if (classBytes.length > MAX_CLASS_BYTES) {
            throw new IllegalArgumentException("class " + expectedInternalName + " exceeds " + MAX_CLASS_BYTES + " bytes");
        }
        int major = classMajor(classBytes);
        int maximumMajor = maximumJavaFeature == Integer.MAX_VALUE
            ? Integer.MAX_VALUE : maximumJavaFeature + 44;
        if (major > maximumMajor) {
            throw new IllegalArgumentException(
                "class " + expectedInternalName + " major " + major
                    + " exceeds target maximum " + maximumMajor);
        }
        ClassReader reader;
        try {
            reader = new ClassReader(classBytes);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("invalid class file " + expectedInternalName, invalid);
        }
        String actual = reader.getClassName();
        if (!expectedInternalName.equals(actual)) {
            throw new IllegalArgumentException(
                "class entry " + expectedInternalName + " contains internal name " + actual);
        }
        rejectProtectedPackage(actual);
    }

    private static int classMajor(byte[] bytes) {
        if (bytes.length < 8 || bytes[0] != (byte) 0xca || bytes[1] != (byte) 0xfe
            || bytes[2] != (byte) 0xba || bytes[3] != (byte) 0xbe) {
            throw new IllegalArgumentException("submission entry is not a JVM class file");
        }
        return ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff);
    }

    private static void rejectProtectedPackage(String internalName) {
        String[] prefixes = {
            "java/", "javax/", "jdk/", "sun/", "com/sun/",
            "net/minecraft/", "com/mojang/", "net/fabricmc/", "net/minecraftforge/",
            "cpw/mods/fml/", "dev/mcrepl/"
        };
        if ("module-info".equals(internalName)) {
            throw new IllegalArgumentException("module-info is not a submission class");
        }
        for (String prefix : prefixes) {
            if (internalName.startsWith(prefix)) {
                throw new IllegalArgumentException("submission class uses protected package: " + internalName);
            }
        }
    }

    private static String classEntryName(String name) {
        if (!name.endsWith(".class") || name.startsWith("/") || name.indexOf('\\') >= 0
            || name.contains("../") || name.contains("/./") || name.startsWith("META-INF/versions/")) {
            throw new IllegalArgumentException("invalid submission entry name: " + name);
        }
        String internalName = name.substring(0, name.length() - 6);
        validateInternalName(internalName);
        return internalName;
    }

    private static String binaryToInternal(String binaryName) {
        if (binaryName == null || binaryName.isEmpty() || binaryName.indexOf('/') >= 0) {
            throw new IllegalArgumentException("invalid binary class name: " + binaryName);
        }
        String internalName = binaryName.replace('.', '/');
        validateInternalName(internalName);
        return internalName;
    }

    private static void validateInternalName(String name) {
        if (name.isEmpty() || name.startsWith("/") || name.endsWith("/") || name.contains("//")) {
            throw new IllegalArgumentException("invalid internal class name: " + name);
        }
        for (int i = 0; i < name.length(); i++) {
            char value = name.charAt(i);
            boolean allowed = value == '/' || value == '$' || value == '_'
                || value >= '0' && value <= '9'
                || value >= 'A' && value <= 'Z'
                || value >= 'a' && value <= 'z';
            if (!allowed) throw new IllegalArgumentException("invalid internal class name: " + name);
        }
    }

    private static String asciiName(byte[] bytes, int offset, int length) {
        for (int i = 0; i < length; i++) {
            int value = bytes[offset + i] & 0xff;
            if (value < 0x20 || value > 0x7e) {
                throw new IllegalArgumentException("submission ZIP names must be printable ASCII");
            }
        }
        return new String(bytes, offset, length, StandardCharsets.US_ASCII);
    }

    private static void require(byte[] bytes, int offset, int length, String label) {
        if (offset < 0 || length < 0 || offset > bytes.length - length) {
            throw new IllegalArgumentException("truncated " + label);
        }
    }

    private static int checkedInt(long value, String label) {
        if (value > Integer.MAX_VALUE) throw new IllegalArgumentException(label + " is too large");
        return (int) value;
    }

    private static int u16(byte[] bytes, int offset) {
        require(bytes, offset, 2, "ZIP integer");
        return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
    }

    private static long u32(byte[] bytes, int offset) {
        require(bytes, offset, 4, "ZIP integer");
        return ((long) bytes[offset] & 0xff)
            | (((long) bytes[offset + 1] & 0xff) << 8)
            | (((long) bytes[offset + 2] & 0xff) << 16)
            | (((long) bytes[offset + 3] & 0xff) << 24);
    }

    static final class Decoded {
        final Map<String, byte[]> classes;
        final int maximumClassMajor;

        Decoded(Map<String, byte[]> classes, int maximumClassMajor) {
            this.classes = Collections.unmodifiableMap(new LinkedHashMap<String, byte[]>(classes));
            this.maximumClassMajor = maximumClassMajor;
        }
    }

    private static final class LocalEntry {
        final int headerOffset;
        final int flags;
        final int method;
        final long crc;
        final int compressedSize;
        final int expandedSize;
        final String name;
        final String internalName;
        final byte[] bytes;

        LocalEntry(
            int headerOffset,
            int flags,
            int method,
            long crc,
            int compressedSize,
            int expandedSize,
            String name,
            String internalName,
            byte[] bytes) {
            this.headerOffset = headerOffset;
            this.flags = flags;
            this.method = method;
            this.crc = crc;
            this.compressedSize = compressedSize;
            this.expandedSize = expandedSize;
            this.name = name;
            this.internalName = internalName;
            this.bytes = bytes;
        }
    }
}
