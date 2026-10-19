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
    static final String CONTENT_TYPE = "application/vnd.mcrepl.submission+zip";
    static final int MAX_ARCHIVE_BYTES = 64 * 1024 * 1024;
    static final int MAX_EXPANDED_BYTES = 64 * 1024 * 1024;
    static final int MAX_CLASS_BYTES = 4 * 1024 * 1024;
    static final int MAX_RESOURCE_BYTES = 16 * 1024 * 1024;
    static final int MAX_CLASSES = 8192;
    static final int MAX_RESOURCES = 8192;
    static final int MAX_ENTRIES = MAX_CLASSES + MAX_RESOURCES;

    private static final int LOCAL_HEADER = 0x04034b50;
    private static final int CENTRAL_HEADER = 0x02014b50;
    private static final int END_HEADER = 0x06054b50;
    private static final int UTF8_FLAG = 1 << 11;

    private SubmissionArchive() {}

    static byte[] pack(Map<String, byte[]> classes) throws IOException {
        return pack(classes, Collections.<String, byte[]>emptyMap());
    }

    static byte[] pack(Map<String, byte[]> classes, Map<String, byte[]> resources) throws IOException {
        List<PackEntry> entries = entries(classes, resources);
        Collections.sort(entries, new Comparator<PackEntry>() {
            @Override
            public int compare(PackEntry left, PackEntry right) {
                return left.name.compareTo(right.name);
            }
        });

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8);
        try {
            for (PackEntry entry : entries) {
                byte[] content = entry.bytes;
                CRC32 crc = new CRC32();
                crc.update(content);
                ZipEntry zipEntry = new ZipEntry(entry.name);
                zipEntry.setMethod(ZipEntry.STORED);
                zipEntry.setSize(content.length);
                zipEntry.setCompressedSize(content.length);
                zipEntry.setCrc(crc.getValue());
                zipEntry.setTime(315532800000L); // 1980-01-01, the stable DOS ZIP epoch.
                zip.putNextEntry(zipEntry);
                zip.write(content);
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

    /** Applies the per-entry and aggregate limits {@link #pack} enforces without building the archive. */
    static void validate(Map<String, byte[]> classes, Map<String, byte[]> resources) {
        entries(classes, resources);
    }

    private static List<PackEntry> entries(Map<String, byte[]> classes, Map<String, byte[]> resources) {
        if (classes == null || resources == null) {
            throw new IllegalArgumentException("submission classes/resources are absent");
        }
        if (classes.isEmpty()) throw new IllegalArgumentException("submission has no classes");
        if (classes.size() > MAX_CLASSES) {
            throw new IllegalArgumentException("submission has more than " + MAX_CLASSES + " classes");
        }
        if (resources.size() > MAX_RESOURCES) {
            throw new IllegalArgumentException("submission has more than " + MAX_RESOURCES + " resources");
        }
        List<PackEntry> entries = new ArrayList<PackEntry>(classes.size() + resources.size());
        long expanded = 0L;
        java.util.Set<String> classNames = new java.util.HashSet<String>();
        for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
            String internalName = binaryToInternal(entry.getKey());
            validateClass(internalName, entry.getValue(), Integer.MAX_VALUE);
            if (!classNames.add(internalName.toLowerCase(java.util.Locale.ROOT))) {
                throw new IllegalArgumentException(
                    "case-insensitive submission class collision: " + entry.getKey());
            }
            entries.add(new PackEntry("classes/" + internalName + ".class", entry.getValue()));
            expanded += entry.getValue().length;
        }
        java.util.Set<String> resourceNames = new java.util.HashSet<String>();
        for (Map.Entry<String, byte[]> entry : resources.entrySet()) {
            validateResource(entry.getKey(), entry.getValue());
            if (!resourceNames.add(entry.getKey().toLowerCase(java.util.Locale.ROOT))) {
                throw new IllegalArgumentException(
                    "case-insensitive submission resource collision: " + entry.getKey());
            }
            entries.add(new PackEntry("resources/" + entry.getKey(), entry.getValue()));
            expanded += entry.getValue().length;
        }
        if (expanded > MAX_EXPANDED_BYTES) {
            throw new IllegalArgumentException("expanded submission exceeds " + MAX_EXPANDED_BYTES + " bytes");
        }
        return entries;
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
        if (totalEntries == 0 || totalEntries > MAX_ENTRIES) {
            throw new IllegalArgumentException("submission entry count is outside 1.." + MAX_ENTRIES);
        }
        int centralOffset = checkedInt(centralOffsetLong, "central directory offset");
        int centralSize = checkedInt(centralSizeLong, "central directory size");
        if (centralOffset < 0 || centralSize < 0 || centralOffset + centralSize != endOffset) {
            throw new IllegalArgumentException("invalid ZIP central directory bounds");
        }

        List<LocalEntry> localEntries = readLocalEntries(archive, centralOffset, totalEntries, maximumJavaFeature);
        validateCentralDirectory(archive, centralOffset, centralSize, localEntries);
        Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
        Map<String, byte[]> resources = new LinkedHashMap<String, byte[]>();
        java.util.Set<String> foldedClasses = new java.util.HashSet<String>();
        java.util.Set<String> foldedResources = new java.util.HashSet<String>();
        int maximumMajor = 0;
        for (LocalEntry entry : localEntries) {
            if (entry.internalName != null) {
                String binaryName = entry.internalName.replace('/', '.');
                if (!foldedClasses.add(binaryName.toLowerCase(java.util.Locale.ROOT))) {
                    throw new IllegalArgumentException(
                        "case-insensitive duplicate class " + binaryName);
                }
                if (classes.put(binaryName, entry.bytes) != null) {
                    throw new IllegalArgumentException("duplicate class " + binaryName);
                }
                maximumMajor = Math.max(maximumMajor, classMajor(entry.bytes));
            } else {
                if (!foldedResources.add(entry.resourceName.toLowerCase(java.util.Locale.ROOT))) {
                    throw new IllegalArgumentException(
                        "case-insensitive duplicate resource " + entry.resourceName);
                }
                if (resources.put(entry.resourceName, entry.bytes) != null) {
                    throw new IllegalArgumentException("duplicate resource " + entry.resourceName);
                }
            }
        }
        if (classes.isEmpty()) throw new IllegalArgumentException("submission has no classes");
        if (classes.size() > MAX_CLASSES || resources.size() > MAX_RESOURCES) {
            throw new IllegalArgumentException("submission entry type count exceeds its limit");
        }
        return new Decoded(classes, resources, maximumMajor);
    }

    static Decoded single(String binaryName, byte[] classBytes, int maximumJavaFeature) {
        String internalName = binaryToInternal(binaryName);
        validateClass(internalName, classBytes, maximumJavaFeature);
        Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
        classes.put(binaryName, classBytes.clone());
        return new Decoded(classes, Collections.<String, byte[]>emptyMap(), classMajor(classBytes));
    }

    static void validateClassEntry(
        String binaryName,
        byte[] classBytes,
        int maximumJavaFeature) {
        validateClass(binaryToInternal(binaryName), classBytes, maximumJavaFeature);
    }

    static void validateResourceEntry(String name, byte[] bytes) {
        validateResource(name, bytes);
    }

    private static List<LocalEntry> readLocalEntries(
        byte[] archive,
        int centralOffset,
        int expectedEntries,
        int maximumJavaFeature) {
        List<LocalEntry> entries = new ArrayList<LocalEntry>();
        int offset = 0;
        long expanded = 0L;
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
            if (compressed != entryExpanded) {
                throw new IllegalArgumentException("invalid stored submission entry");
            }
            require(archive, offset + 30, nameLength + extraLength + compressed, "ZIP entry");
            String name = asciiName(archive, offset + 30, nameLength);
            if (extraLength != 0) throw new IllegalArgumentException("ZIP extra fields are unsupported: " + name);
            byte[] entryBytes = Arrays.copyOfRange(
                archive,
                offset + 30 + nameLength,
                offset + 30 + nameLength + compressed);
            CRC32 actualCrc = new CRC32();
            actualCrc.update(entryBytes);
            if (actualCrc.getValue() != crc) throw new IllegalArgumentException("CRC mismatch for " + name);
            String internalName = null;
            String resourceName = null;
            if (name.startsWith("classes/")) {
                internalName = classEntryName(name.substring("classes/".length()));
                validateClass(internalName, entryBytes, maximumJavaFeature);
            } else if (name.startsWith("resources/")) {
                resourceName = name.substring("resources/".length());
                validateResource(resourceName, entryBytes);
            } else {
                throw new IllegalArgumentException(
                    "submission entries must be under classes/ or resources/: " + name);
            }
            expanded += entryExpanded;
            if (expanded > MAX_EXPANDED_BYTES) {
                throw new IllegalArgumentException("expanded submission exceeds " + MAX_EXPANDED_BYTES + " bytes");
            }
            entries.add(new LocalEntry(
                headerOffset, flags, method, crc, compressed, entryExpanded,
                name, internalName, resourceName, entryBytes));
            if (entries.size() > MAX_ENTRIES) throw new IllegalArgumentException("too many submission entries");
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
            "net/neoforged/", "cpw/mods/fml/", "dev/mcrepl/"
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
        if (!name.endsWith(".class")) {
            throw new IllegalArgumentException("invalid submission entry name: " + name);
        }
        // Rejects '.', '-', and '\', so traversal and META-INF/versions names cannot pass.
        String internalName = name.substring(0, name.length() - 6);
        validateInternalName(internalName);
        return internalName;
    }

    private static void validateResource(String name, byte[] bytes) {
        SourceGraph.validateLogicalPath(name, "submission resource");
        if (bytes == null || bytes.length > MAX_RESOURCE_BYTES) {
            throw new IllegalArgumentException(
                "resource " + name + " exceeds " + MAX_RESOURCE_BYTES + " bytes");
        }
        for (int index = 0; index < name.length(); index++) {
            char value = name.charAt(index);
            if (value < 0x20 || value > 0x7e) {
                throw new IllegalArgumentException(
                    "submission resource names must be printable ASCII: " + name);
            }
        }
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
        final Map<String, byte[]> resources;
        final int maximumClassMajor;

        Decoded(
            Map<String, byte[]> classes,
            Map<String, byte[]> resources,
            int maximumClassMajor) {
            this.classes = Collections.unmodifiableMap(new LinkedHashMap<String, byte[]>(classes));
            this.resources = immutableBytes(resources);
            this.maximumClassMajor = maximumClassMajor;
        }

        private static Map<String, byte[]> immutableBytes(Map<String, byte[]> input) {
            Map<String, byte[]> result = new LinkedHashMap<String, byte[]>();
            for (Map.Entry<String, byte[]> entry : input.entrySet()) {
                result.put(entry.getKey(), entry.getValue().clone());
            }
            return Collections.unmodifiableMap(result);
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
        final String resourceName;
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
            String resourceName,
            byte[] bytes) {
            this.headerOffset = headerOffset;
            this.flags = flags;
            this.method = method;
            this.crc = crc;
            this.compressedSize = compressedSize;
            this.expandedSize = expandedSize;
            this.name = name;
            this.internalName = internalName;
            this.resourceName = resourceName;
            this.bytes = bytes;
        }
    }

    private static final class PackEntry {
        final String name;
        final byte[] bytes;

        PackEntry(String name, byte[] bytes) {
            this.name = name;
            this.bytes = bytes;
        }
    }
}
