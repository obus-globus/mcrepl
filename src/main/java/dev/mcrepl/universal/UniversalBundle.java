package dev.mcrepl.universal;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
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
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.SingleXZInputStream;
import org.tukaani.xz.XZ;
import org.tukaani.xz.XZOutputStream;

/** Deterministic, source-free universal REPL bundle and JRE-safe target selector. */
final class UniversalBundle {
    static final String MANIFEST = "META-INF/mcrepl.json";
    static final int SCHEMA = 3;
    static final int MAX_BUNDLE_BYTES = 128 * 1024 * 1024;
    static final int MAX_EXPANDED_BUNDLE_BYTES = 128 * 1024 * 1024;
    static final int MAX_MANIFEST_BYTES = 2 * 1024 * 1024;
    static final int MAX_VARIANTS = 4096;
    static final int MAX_TOTAL_ENTRIES = 65536;
    private static final int MAX_XZ_DICTIONARY_BYTES = 16 * 1024 * 1024;
    private static final int MAX_XZ_DECODER_MEMORY_KIB = 32 * 1024;
    private static final byte[] MAGIC = new byte[] {
        (byte) 'M', (byte) 'C', (byte) 'R', (byte) 'E',
        (byte) 'P', (byte) 'L', (byte) 3, (byte) '\n'
    };
    private static final int HEADER_BYTES = MAGIC.length + 4;

    private UniversalBundle() {}

    static byte[] pack(
        String sourceSha256,
        String catalogIdentity,
        List<Variant> supplied) throws Exception {
        requireSha256(sourceSha256, "source SHA-256");
        requireText(catalogIdentity, "catalog identity", 512);
        if (supplied == null || supplied.isEmpty() || supplied.size() > MAX_VARIANTS) {
            throw new IllegalArgumentException("bundle variant count is outside 1.." + MAX_VARIANTS);
        }
        List<Variant> variants = new ArrayList<Variant>(supplied);
        Collections.sort(variants, new Comparator<Variant>() {
            @Override
            public int compare(Variant left, Variant right) {
                return left.selectorKey().compareTo(right.selectorKey());
            }
        });

        Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        List<Object> manifestVariants = new ArrayList<Object>();
        Map<String, PayloadMembership> payloadMembership =
            new LinkedHashMap<String, PayloadMembership>();
        String previousSelector = null;
        for (int index = 0; index < variants.size(); index++) {
            Variant variant = variants.get(index);
            String selector = variant.selectorKey();
            if (selector.equals(previousSelector)) {
                throw new IllegalArgumentException("duplicate bundle target selector " + selector);
            }
            previousSelector = selector;
            SubmissionArchive.pack(variant.classes, variant.resources);

            String id = String.format(Locale.ROOT, "v%05d", Integer.valueOf(index));
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("id", id);
            row.put("minecraftVersion", variant.minecraftVersion);
            row.put("loader", variant.loader);
            row.put("side", variant.side);
            if (variant.runtimeNamespace != null) row.put("runtimeNamespace", variant.runtimeNamespace);
            row.put("minimumJavaFeature", Integer.valueOf(variant.minimumJavaFeature));
            row.put("entryClass", variant.entryClass);
            row.put("requirements", variant.requirements.manifest());
            row.put("provenance", variant.provenance);

            List<String> names = new ArrayList<String>(variant.classes.keySet());
            Collections.sort(names);
            for (String name : names) {
                byte[] bytes = variant.classes.get(name);
                String hash = sha256(bytes);
                String path = objectPath(hash);
                putObject(entries, path, bytes);
                recordPayload(payloadMembership, "class", name, path, hash, bytes.length, id);
            }

            List<String> resourceNames = new ArrayList<String>(variant.resources.keySet());
            Collections.sort(resourceNames);
            for (String name : resourceNames) {
                byte[] bytes = variant.resources.get(name);
                String hash = sha256(bytes);
                String path = objectPath(hash);
                putObject(entries, path, bytes);
                recordPayload(payloadMembership, "resource", name, path, hash, bytes.length, id);
            }
            manifestVariants.add(row);
        }

        List<Object> manifestLayers = layers(payloadMembership);

        Map<String, Object> manifest = new LinkedHashMap<String, Object>();
        manifest.put("format", "mcrepl-universal");
        manifest.put("schema", Integer.valueOf(SCHEMA));
        manifest.put("toolVersion", Bootstrap.VERSION);
        manifest.put("sourceSha256", sourceSha256);
        manifest.put("catalogIdentity", catalogIdentity);
        manifest.put("variants", manifestVariants);
        manifest.put("layers", manifestLayers);
        byte[] manifestBytes = Json.encode(manifest).getBytes(StandardCharsets.UTF_8);
        if (manifestBytes.length > MAX_MANIFEST_BYTES) {
            throw new IllegalArgumentException("bundle manifest exceeds " + MAX_MANIFEST_BYTES + " bytes");
        }
        entries.put(MANIFEST, manifestBytes);
        return compress(zip(entries));
    }

    /**
     * Reads the lifecycle identity without selecting, unpacking, or validating a target payload.
     * Universal REPL variants must retain one entry-class identity across every target.
     */
    static String entryClass(byte[] bundle) throws Exception {
        Map<String, byte[]> entries = bundleEntries(bundle);
        Map<String, Object> manifest = manifest(entries);
        List<Object> rows = list(manifest.get("variants"), "manifest variants");
        if (rows.isEmpty() || rows.size() > MAX_VARIANTS) {
            throw new IllegalArgumentException(
                "bundle variant count is outside 1.." + MAX_VARIANTS);
        }
        String entryClass = null;
        for (Object rawRow : rows) {
            DecodedVariant variant = DecodedVariant.decode(
                object(rawRow, "bundle variant"));
            if (entryClass == null) {
                entryClass = variant.entryClass;
            } else if (!entryClass.equals(variant.entryClass)) {
                throw new IllegalArgumentException(
                    "bundle variants do not share one lifecycle entry class: "
                        + entryClass + " and " + variant.entryClass);
            }
        }
        return entryClass;
    }

    static Selected select(byte[] bundle, Map<String, Object> targetInfo) throws Exception {
        Map<String, byte[]> entries = bundleEntries(bundle);
        Map<String, Object> manifest = manifest(entries);
        List<Object> rows = list(manifest.get("variants"), "manifest variants");
        if (rows.isEmpty() || rows.size() > MAX_VARIANTS) {
            throw new IllegalArgumentException("bundle variant count is outside 1.." + MAX_VARIANTS);
        }

        RuntimeTarget runtime = RuntimeTarget.from(targetInfo);
        Set<String> referenced = new LinkedHashSet<String>();
        referenced.add(MANIFEST);
        List<DecodedVariant> decoded = new ArrayList<DecodedVariant>();
        Map<String, DecodedVariant> decodedById = new LinkedHashMap<String, DecodedVariant>();
        Set<String> ids = new LinkedHashSet<String>();
        Set<String> selectors = new LinkedHashSet<String>();
        for (Object rawRow : rows) {
            DecodedVariant variant = DecodedVariant.decode(
                object(rawRow, "bundle variant"));
            if (!ids.add(variant.id)) throw new IllegalArgumentException("duplicate bundle variant id " + variant.id);
            if (!selectors.add(variant.selectorKey())) {
                throw new IllegalArgumentException("duplicate bundle target selector " + variant.selectorKey());
            }
            decoded.add(variant);
            decodedById.put(variant.id, variant);
        }
        decodeLayers(
            list(manifest.get("layers"), "manifest layers"),
            decodedById, entries, referenced);
        for (DecodedVariant variant : decoded) variant.validatePayload();
        if (!referenced.equals(entries.keySet())) {
            Set<String> unexpected = new LinkedHashSet<String>(entries.keySet());
            unexpected.removeAll(referenced);
            throw new IllegalArgumentException("bundle contains unreferenced entries " + unexpected);
        }

        DecodedVariant selected = null;
        List<String> available = new ArrayList<String>();
        for (DecodedVariant variant : decoded) {
            available.add(variant.selectorKey());
            if (!variant.matches(runtime)) continue;
            if (selected != null) {
                throw new IllegalArgumentException("bundle target " + runtime
                    + " ambiguously matches " + selected.selectorKey() + " and " + variant.selectorKey());
            }
            selected = variant;
        }
        if (selected == null) {
            throw new IllegalArgumentException("bundle has no variant for " + runtime + "; available=" + available);
        }
        if (selected.minimumJavaFeature > runtime.javaFeature) {
            throw new IllegalArgumentException("bundle variant " + selected.selectorKey()
                + " requires Java " + selected.minimumJavaFeature + " but target has Java " + runtime.javaFeature);
        }
        return new Selected(
            SubmissionArchive.pack(selected.classes, selected.resources),
            selected.entryClass,
            ExecutionModes.declared(selected.classes.get(selected.entryClass)),
            selected.selectorKey(),
            string(manifest.get("sourceSha256"), "source SHA-256"), selected.requirements);
    }

    private static Map<String, byte[]> bundleEntries(byte[] bundle) throws Exception {
        if (bundle == null || bundle.length == 0 || bundle.length > MAX_BUNDLE_BYTES) {
            throw new IllegalArgumentException("bundle size is outside 1.." + MAX_BUNDLE_BYTES);
        }
        return unzip(expand(bundle));
    }

    private static Map<String, Object> manifest(Map<String, byte[]> entries) {
        byte[] manifestBytes = entries.get(MANIFEST);
        if (manifestBytes == null) throw new IllegalArgumentException("bundle has no " + MANIFEST);
        if (manifestBytes.length > MAX_MANIFEST_BYTES) {
            throw new IllegalArgumentException("bundle manifest exceeds " + MAX_MANIFEST_BYTES + " bytes");
        }
        Map<String, Object> manifest = Json.decodeObject(
            new String(manifestBytes, StandardCharsets.UTF_8));
        requireEquals("mcrepl-universal", string(manifest.get("format"), "manifest format"),
            "manifest format");
        if (number(manifest.get("schema"), "manifest schema") != SCHEMA) {
            throw new IllegalArgumentException("unsupported bundle schema " + manifest.get("schema"));
        }
        requireText(string(manifest.get("toolVersion"), "tool version"), "tool version", 128);
        requireSha256(string(manifest.get("sourceSha256"), "source SHA-256"), "source SHA-256");
        requireText(string(manifest.get("catalogIdentity"), "catalog identity"), "catalog identity", 512);
        return manifest;
    }

    private static byte[] zip(Map<String, byte[]> supplied) throws IOException {
        if (supplied.size() > MAX_TOTAL_ENTRIES) throw new IllegalArgumentException("too many bundle entries");
        List<String> names = new ArrayList<String>(supplied.keySet());
        Collections.sort(names);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8);
        try {
            for (String name : names) {
                safeEntryName(name);
                byte[] value = supplied.get(name);
                CRC32 crc = new CRC32();
                crc.update(value);
                ZipEntry entry = new ZipEntry(name);
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(value.length);
                entry.setCompressedSize(value.length);
                entry.setCrc(crc.getValue());
                entry.setTime(315532800000L);
                zip.putNextEntry(entry);
                zip.write(value);
                zip.closeEntry();
            }
        } finally {
            zip.close();
        }
        byte[] result = bytes.toByteArray();
        if (result.length > MAX_EXPANDED_BUNDLE_BYTES) {
            throw new IllegalArgumentException(
                "expanded bundle exceeds " + MAX_EXPANDED_BUNDLE_BYTES + " bytes");
        }
        return result;
    }

    private static byte[] compress(byte[] expanded) throws IOException {
        if (expanded.length == 0 || expanded.length > MAX_EXPANDED_BUNDLE_BYTES) {
            throw new IllegalArgumentException(
                "expanded bundle size is outside 1.." + MAX_EXPANDED_BUNDLE_BYTES);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(MAGIC);
        writeInt(bytes, expanded.length);
        LZMA2Options options = new LZMA2Options(7);
        options.setDictSize(xzDictionarySize(expanded.length));
        options.setNiceLen(LZMA2Options.NICE_LEN_MAX);
        XZOutputStream compressed = new XZOutputStream(bytes, options, XZ.CHECK_CRC32);
        try {
            compressed.write(expanded);
            compressed.finish();
        } finally {
            compressed.close();
        }
        byte[] result = bytes.toByteArray();
        if (result.length > MAX_BUNDLE_BYTES) {
            throw new IllegalArgumentException("bundle exceeds " + MAX_BUNDLE_BYTES + " bytes");
        }
        return result;
    }

    private static byte[] expand(byte[] bundle) {
        if (bundle.length < HEADER_BYTES + 12) {
            throw new IllegalArgumentException("bundle compression envelope is truncated");
        }
        for (int index = 0; index < MAGIC.length; index++) {
            if (bundle[index] != MAGIC[index]) {
                throw new IllegalArgumentException("bundle has invalid compression envelope magic");
            }
        }
        int expected = readInt(bundle, MAGIC.length);
        if (expected <= 0 || expected > MAX_EXPANDED_BUNDLE_BYTES) {
            throw new IllegalArgumentException(
                "expanded bundle size is outside 1.." + MAX_EXPANDED_BUNDLE_BYTES);
        }

        byte[] expanded = new byte[expected];
        ByteArrayInputStream source = new ByteArrayInputStream(
            bundle, HEADER_BYTES, bundle.length - HEADER_BYTES);
        try {
            SingleXZInputStream compressed = new SingleXZInputStream(
                source, MAX_XZ_DECODER_MEMORY_KIB);
            try {
                int offset = 0;
                while (offset < expanded.length) {
                    int read = compressed.read(expanded, offset, expanded.length - offset);
                    if (read < 0) break;
                    offset += read;
                }
                if (offset != expanded.length) {
                    throw new IllegalArgumentException(
                        "expanded bundle size is " + offset + ", expected " + expanded.length);
                }
                if (compressed.read() >= 0) {
                    throw new IllegalArgumentException("expanded bundle exceeds its declared size");
                }
            } finally {
                compressed.close();
            }
        } catch (IOException failure) {
            throw new IllegalArgumentException("bundle XZ stream is invalid", failure);
        }
        if (source.available() != 0) {
            throw new IllegalArgumentException("bundle has trailing compressed data");
        }
        return expanded;
    }

    private static int xzDictionarySize(int expandedBytes) {
        int dictionary = LZMA2Options.DICT_SIZE_MIN;
        while (dictionary < expandedBytes && dictionary < MAX_XZ_DICTIONARY_BYTES) {
            dictionary <<= 1;
        }
        return dictionary;
    }

    private static void writeInt(ByteArrayOutputStream output, int value) {
        output.write((value >>> 24) & 0xff);
        output.write((value >>> 16) & 0xff);
        output.write((value >>> 8) & 0xff);
        output.write(value & 0xff);
    }

    private static int readInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xff) << 24)
            | ((bytes[offset + 1] & 0xff) << 16)
            | ((bytes[offset + 2] & 0xff) << 8)
            | (bytes[offset + 3] & 0xff);
    }

    private static Map<String, byte[]> unzip(byte[] bundle) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<String, byte[]>();
        ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bundle), StandardCharsets.UTF_8);
        int expanded = 0;
        try {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) throw new IllegalArgumentException("bundle directories are not permitted");
                if (entry.getMethod() != ZipEntry.STORED) {
                    throw new IllegalArgumentException("bundle entries must be stored: " + entry.getName());
                }
                String name = entry.getName();
                safeEntryName(name);
                int maximum = MANIFEST.equals(name)
                    ? MAX_MANIFEST_BYTES
                    : Math.max(SubmissionArchive.MAX_CLASS_BYTES, SubmissionArchive.MAX_RESOURCE_BYTES);
                byte[] value = readBounded(zip, maximum);
                expanded += value.length;
                if (expanded > MAX_EXPANDED_BUNDLE_BYTES) {
                    throw new IllegalArgumentException("expanded bundle is too large");
                }
                if (result.put(name, value) != null) {
                    throw new IllegalArgumentException("duplicate bundle entry " + name);
                }
                if (result.size() > MAX_TOTAL_ENTRIES) throw new IllegalArgumentException("too many bundle entries");
                zip.closeEntry();
            }
        } finally {
            zip.close();
        }
        if (result.isEmpty()) throw new IllegalArgumentException("bundle ZIP is empty");
        return result;
    }

    private static byte[] readBounded(ZipInputStream input, int maximum) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (result.size() > maximum - read) {
                throw new IllegalArgumentException("bundle entry exceeds " + maximum + " bytes");
            }
            result.write(buffer, 0, read);
        }
        return result.toByteArray();
    }

    private static void safeEntryName(String name) {
        if (name == null || name.isEmpty() || name.startsWith("/") || name.endsWith("/")
            || name.indexOf('\\') >= 0 || name.contains("../") || name.contains("/./")
            || name.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("unsafe bundle entry name " + name);
        }
        for (int index = 0; index < name.length(); index++) {
            char value = name.charAt(index);
            if (value < 0x20 || value > 0x7e) {
                throw new IllegalArgumentException("bundle entry names must be printable ASCII");
            }
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder result = new StringBuilder(64);
        for (byte value : digest) result.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return result.toString();
    }

    private static String objectPath(String sha256) {
        return "objects/" + sha256;
    }

    private static void putObject(Map<String, byte[]> entries, String path, byte[] bytes) {
        byte[] previous = entries.get(path);
        if (previous == null) {
            entries.put(path, bytes.clone());
        } else if (!java.util.Arrays.equals(previous, bytes)) {
            throw new IllegalArgumentException("content-addressed bundle object collision " + path);
        }
    }

    private static void recordPayload(
        Map<String, PayloadMembership> payloads,
        String kind,
        String name,
        String path,
        String hash,
        int size,
        String targetId) {
        String key = kind + '\n' + name + '\n' + hash;
        PayloadMembership payload = payloads.get(key);
        if (payload == null) {
            payload = new PayloadMembership(kind, name, path, hash, size);
            payloads.put(key, payload);
        }
        payload.targets.add(targetId);
    }

    private static List<Object> layers(Map<String, PayloadMembership> payloads) {
        Map<String, List<PayloadMembership>> groups =
            new java.util.TreeMap<String, List<PayloadMembership>>();
        for (PayloadMembership payload : payloads.values()) {
            String membership = join(payload.targets);
            List<PayloadMembership> group = groups.get(membership);
            if (group == null) {
                group = new ArrayList<PayloadMembership>();
                groups.put(membership, group);
            }
            group.add(payload);
        }
        List<Object> result = new ArrayList<Object>();
        int index = 0;
        for (Map.Entry<String, List<PayloadMembership>> grouped : groups.entrySet()) {
            List<PayloadMembership> payload = grouped.getValue();
            Collections.sort(payload, new Comparator<PayloadMembership>() {
                @Override
                public int compare(PayloadMembership left, PayloadMembership right) {
                    int kind = left.kind.compareTo(right.kind);
                    if (kind != 0) return kind;
                    int name = left.name.compareTo(right.name);
                    return name != 0 ? name : left.hash.compareTo(right.hash);
                }
            });
            Map<String, Object> layer = new LinkedHashMap<String, Object>();
            layer.put("id", String.format(Locale.ROOT, "l%05d", Integer.valueOf(index++)));
            layer.put("targets", new ArrayList<String>(payload.get(0).targets));
            List<Object> classes = new ArrayList<Object>();
            List<Object> resources = new ArrayList<Object>();
            for (PayloadMembership item : payload) {
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("name", item.name);
                row.put("path", item.path);
                row.put("size", Integer.valueOf(item.size));
                row.put("sha256", item.hash);
                ("class".equals(item.kind) ? classes : resources).add(row);
            }
            layer.put("classes", classes);
            layer.put("resources", resources);
            result.add(layer);
        }
        return result;
    }

    private static String join(Set<String> values) {
        StringBuilder result = new StringBuilder();
        for (String value : values) {
            if (result.length() > 0) result.append(',');
            result.append(value);
        }
        return result.toString();
    }

    private static void decodeLayers(
        List<Object> rows,
        Map<String, DecodedVariant> variants,
        Map<String, byte[]> entries,
        Set<String> referenced) throws Exception {
        if (rows.isEmpty() || rows.size() > MAX_TOTAL_ENTRIES) {
            throw new IllegalArgumentException(
                "bundle layer count is outside 1.." + MAX_TOTAL_ENTRIES);
        }
        Set<String> layerIds = new LinkedHashSet<String>();
        int payloadEntries = 0;
        for (Object rawLayer : rows) {
            Map<String, Object> layer = object(rawLayer, "bundle layer");
            String id = string(layer.get("id"), "layer id");
            if (!id.matches("l[0-9]{5}") || !layerIds.add(id)) {
                throw new IllegalArgumentException("invalid or duplicate layer id " + id);
            }
            List<Object> rawTargets = list(layer.get("targets"), "layer targets");
            if (rawTargets.isEmpty() || rawTargets.size() > MAX_VARIANTS) {
                throw new IllegalArgumentException("layer target count is outside 1.." + MAX_VARIANTS);
            }
            List<DecodedVariant> targets = new ArrayList<DecodedVariant>();
            Set<String> targetIds = new LinkedHashSet<String>();
            int minimumJava = Integer.MAX_VALUE;
            for (Object rawTarget : rawTargets) {
                String targetId = string(rawTarget, "layer target id");
                DecodedVariant target = variants.get(targetId);
                if (target == null || !targetIds.add(targetId)) {
                    throw new IllegalArgumentException(
                        "unknown or duplicate layer target " + targetId);
                }
                targets.add(target);
                minimumJava = Math.min(minimumJava, target.minimumJavaFeature);
            }
            List<Object> classes = list(layer.get("classes"), "layer classes");
            List<Object> resources = list(layer.get("resources"), "layer resources");
            if (classes.isEmpty() && resources.isEmpty()) {
                throw new IllegalArgumentException("bundle layer " + id + " has no payload entries");
            }
            payloadEntries += classes.size() + resources.size();
            if (payloadEntries > MAX_TOTAL_ENTRIES) {
                throw new IllegalArgumentException("bundle has too many layered payload entries");
            }
            for (Object rawClass : classes) {
                PayloadRow payload = decodePayload(
                    object(rawClass, "layer class"), "class", entries, referenced);
                SubmissionArchive.validateClassEntry(payload.name, payload.bytes, minimumJava);
                for (DecodedVariant target : targets) target.addClass(payload.name, payload.bytes);
            }
            for (Object rawResource : resources) {
                PayloadRow payload = decodePayload(
                    object(rawResource, "layer resource"), "resource", entries, referenced);
                SubmissionArchive.validateResourceEntry(payload.name, payload.bytes);
                for (DecodedVariant target : targets) target.addResource(payload.name, payload.bytes);
            }
        }
    }

    private static PayloadRow decodePayload(
        Map<String, Object> row,
        String kind,
        Map<String, byte[]> entries,
        Set<String> referenced) throws Exception {
        String name = string(row.get("name"), kind + " name");
        if ("class".equals(kind)) {
            name = normalized(name, "class name");
        } else {
            SourceGraph.validateLogicalPath(name, "bundle resource");
        }
        String path = string(row.get("path"), kind + " path");
        safeEntryName(path);
        int size = number(row.get("size"), kind + " size");
        String expectedHash = string(row.get("sha256"), kind + " SHA-256");
        requireSha256(expectedHash, kind + " SHA-256");
        if (!objectPath(expectedHash).equals(path)) {
            throw new IllegalArgumentException(
                kind + " object path does not match its SHA-256: " + path);
        }
        byte[] bytes = entries.get(path);
        if (bytes == null) throw new IllegalArgumentException("bundle object is absent: " + path);
        referenced.add(path);
        if (size != bytes.length) throw new IllegalArgumentException(kind + " size mismatch for " + path);
        if (!expectedHash.equals(sha256(bytes))) {
            throw new IllegalArgumentException(kind + " SHA-256 mismatch for " + path);
        }
        return new PayloadRow(name, bytes);
    }

    private static void requireSha256(String value, String label) {
        if (value == null || value.length() != 64) throw new IllegalArgumentException(label + " is invalid");
        for (int index = 0; index < value.length(); index++) {
            char digit = value.charAt(index);
            if (!(digit >= '0' && digit <= '9') && !(digit >= 'a' && digit <= 'f')) {
                throw new IllegalArgumentException(label + " must be lowercase hexadecimal");
            }
        }
    }

    private static void requireText(String value, String label, int maximum) {
        if (value == null || value.isEmpty() || value.length() > maximum) {
            throw new IllegalArgumentException(label + " is empty or too long");
        }
    }

    private static void requireEquals(String expected, String actual, String label) {
        if (!expected.equals(actual)) {
            throw new IllegalArgumentException(label + " is " + actual + ", expected " + expected);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String label) {
        if (!(value instanceof Map)) throw new IllegalArgumentException(label + " is absent or invalid");
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value, String label) {
        if (!(value instanceof List)) throw new IllegalArgumentException(label + " is absent or invalid");
        return (List<Object>) value;
    }

    private static String string(Object value, String label) {
        if (!(value instanceof String)) throw new IllegalArgumentException(label + " is absent or invalid");
        return (String) value;
    }

    private static int number(Object value, String label) {
        if (!(value instanceof Number)) throw new IllegalArgumentException(label + " is absent or invalid");
        long number = ((Number) value).longValue();
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(label + " is outside integer range");
        }
        return (int) number;
    }

    static final class Variant {
        final String minecraftVersion;
        final String loader;
        final String side;
        final String runtimeNamespace;
        final int minimumJavaFeature;
        final String entryClass;
        final Map<String, byte[]> classes;
        final Map<String, byte[]> resources;
        final ExecutionRequirements requirements;
        final Map<String, Object> provenance;

        Variant(
            String minecraftVersion,
            String loader,
            String side,
            String runtimeNamespace,
            int minimumJavaFeature,
            String entryClass,
            Map<String, byte[]> classes,
            ExecutionRequirements requirements,
            Map<String, Object> provenance) {
            this(
                minecraftVersion, loader, side, runtimeNamespace, minimumJavaFeature,
                entryClass, classes, Collections.<String, byte[]>emptyMap(),
                requirements, provenance);
        }

        Variant(
            String minecraftVersion,
            String loader,
            String side,
            String runtimeNamespace,
            int minimumJavaFeature,
            String entryClass,
            Map<String, byte[]> classes,
            Map<String, byte[]> resources,
            ExecutionRequirements requirements,
            Map<String, Object> provenance) {
            this.minecraftVersion = normalized(minecraftVersion, "Minecraft version");
            this.loader = normalizeLoader(loader);
            this.side = normalizeSide(side);
            this.runtimeNamespace = emptyToNull(runtimeNamespace);
            if (minimumJavaFeature < 8 || minimumJavaFeature > 100) {
                throw new IllegalArgumentException("minimum Java feature is invalid: " + minimumJavaFeature);
            }
            this.minimumJavaFeature = minimumJavaFeature;
            this.entryClass = normalized(entryClass, "entry class");
            if (classes == null || classes.isEmpty()) throw new IllegalArgumentException("variant has no classes");
            Map<String, byte[]> copy = new LinkedHashMap<String, byte[]>();
            for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
                if (entry.getValue() == null) throw new IllegalArgumentException("variant has null class bytes");
                copy.put(entry.getKey(), entry.getValue().clone());
            }
            if (!copy.containsKey(entryClass)) {
                throw new IllegalArgumentException("variant entry class is absent: " + entryClass);
            }
            this.classes = Collections.unmodifiableMap(copy);
            Map<String, byte[]> resourceCopy = new LinkedHashMap<String, byte[]>();
            if (resources != null) {
                for (Map.Entry<String, byte[]> entry : resources.entrySet()) {
                    if (entry.getValue() == null) {
                        throw new IllegalArgumentException("variant has null resource bytes");
                    }
                    resourceCopy.put(entry.getKey(), entry.getValue().clone());
                }
            }
            this.resources = Collections.unmodifiableMap(resourceCopy);
            this.requirements = requirements == null ? ExecutionRequirements.NONE : requirements;
            this.provenance = provenance == null
                ? Collections.<String, Object>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(provenance));
        }

        String selectorKey() {
            return minecraftVersion + '/' + loader + '/' + side
                + (runtimeNamespace == null ? "" : '/' + runtimeNamespace);
        }
    }

    static final class Selected {
        final byte[] submissionArchive;
        final String entryClass;
        /** The selected entry class's {@code @ReplMode} lane, or null. */
        final String declaredMode;
        final String selector;
        final String sourceSha256;
        final ExecutionRequirements requirements;

        Selected(
            byte[] submissionArchive,
            String entryClass,
            String declaredMode,
            String selector,
            String sourceSha256,
            ExecutionRequirements requirements) {
            this.submissionArchive = submissionArchive.clone();
            this.entryClass = entryClass;
            this.declaredMode = declaredMode;
            this.selector = selector;
            this.sourceSha256 = sourceSha256;
            this.requirements = requirements;
        }
    }

    private static final class PayloadMembership {
        final String kind;
        final String name;
        final String path;
        final String hash;
        final int size;
        final Set<String> targets = new LinkedHashSet<String>();

        PayloadMembership(String kind, String name, String path, String hash, int size) {
            this.kind = kind;
            this.name = name;
            this.path = path;
            this.hash = hash;
            this.size = size;
        }
    }

    private static final class PayloadRow {
        final String name;
        final byte[] bytes;

        PayloadRow(String name, byte[] bytes) {
            this.name = name;
            this.bytes = bytes;
        }
    }

    private static final class DecodedVariant {
        final String id;
        final String minecraftVersion;
        final String loader;
        final String side;
        final String runtimeNamespace;
        final int minimumJavaFeature;
        final String entryClass;
        final Map<String, byte[]> classes = new LinkedHashMap<String, byte[]>();
        final Map<String, byte[]> resources = new LinkedHashMap<String, byte[]>();
        final Set<String> foldedClasses = new LinkedHashSet<String>();
        final Set<String> foldedResources = new LinkedHashSet<String>();
        final ExecutionRequirements requirements;

        DecodedVariant(
            String id,
            String minecraftVersion,
            String loader,
            String side,
            String runtimeNamespace,
            int minimumJavaFeature,
            String entryClass,
            ExecutionRequirements requirements) {
            this.id = id;
            this.minecraftVersion = minecraftVersion;
            this.loader = loader;
            this.side = side;
            this.runtimeNamespace = runtimeNamespace;
            this.minimumJavaFeature = minimumJavaFeature;
            this.entryClass = entryClass;
            this.requirements = requirements;
        }

        static DecodedVariant decode(Map<String, Object> row) {
            String id = string(row.get("id"), "variant id");
            if (!id.matches("v[0-9]{5}")) throw new IllegalArgumentException("invalid variant id " + id);
            String version = normalized(string(row.get("minecraftVersion"), "Minecraft version"),
                "Minecraft version");
            String loader = normalizeLoader(string(row.get("loader"), "loader"));
            String side = normalizeSide(string(row.get("side"), "side"));
            String namespace = row.containsKey("runtimeNamespace")
                ? emptyToNull(string(row.get("runtimeNamespace"), "runtime namespace")) : null;
            int minimumJava = number(row.get("minimumJavaFeature"), "minimum Java feature");
            if (minimumJava < 8 || minimumJava > 100) {
                throw new IllegalArgumentException("minimum Java feature is invalid: " + minimumJava);
            }
            String entryClass = normalized(string(row.get("entryClass"), "entry class"), "entry class");
            ExecutionRequirements requirements = ExecutionRequirements.decode(row.get("requirements"));
            object(row.get("provenance"), "variant provenance");
            return new DecodedVariant(id, version, loader, side, namespace,
                minimumJava, entryClass, requirements);
        }

        void addClass(String name, byte[] bytes) {
            if (classes.size() >= SubmissionArchive.MAX_CLASSES) {
                throw new IllegalArgumentException(
                    "variant " + id + " has too many classes");
            }
            if (!foldedClasses.add(name.toLowerCase(Locale.ROOT))
                || classes.put(name, bytes) != null) {
                throw new IllegalArgumentException(
                    "conflicting layered class " + name + " in variant " + id);
            }
        }

        void addResource(String name, byte[] bytes) {
            if (resources.size() >= SubmissionArchive.MAX_RESOURCES) {
                throw new IllegalArgumentException(
                    "variant " + id + " has too many resources");
            }
            if (!foldedResources.add(name.toLowerCase(Locale.ROOT))
                || resources.put(name, bytes) != null) {
                throw new IllegalArgumentException(
                    "conflicting layered resource " + name + " in variant " + id);
            }
        }

        void validatePayload() {
            if (classes.isEmpty() || !classes.containsKey(entryClass)) {
                throw new IllegalArgumentException(
                    "variant " + id + " entry class is absent: " + entryClass);
            }
        }

        boolean matches(RuntimeTarget target) {
            return minecraftVersion.equals(target.minecraftVersion)
                && loader.equals(target.loader)
                && side.equals(target.side)
                && (runtimeNamespace == null || runtimeNamespace.equals(target.runtimeNamespace));
        }

        String selectorKey() {
            return minecraftVersion + '/' + loader + '/' + side
                + (runtimeNamespace == null ? "" : '/' + runtimeNamespace);
        }
    }

    private static final class RuntimeTarget {
        final String minecraftVersion;
        final String loader;
        final String side;
        final String runtimeNamespace;
        final int javaFeature;

        RuntimeTarget(
            String minecraftVersion,
            String loader,
            String side,
            String runtimeNamespace,
            int javaFeature) {
            this.minecraftVersion = minecraftVersion;
            this.loader = loader;
            this.side = side;
            this.runtimeNamespace = runtimeNamespace;
            this.javaFeature = javaFeature;
        }

        static RuntimeTarget from(Map<String, Object> info) {
            Map<String, Object> target = object(info.get("target"), "target identity");
            String version = normalized(string(target.get("minecraftVersion"), "target Minecraft version"),
                "target Minecraft version");
            String loader = normalizeLoader(string(target.get("loader"), "target loader"));
            String side = normalizeSide(string(target.get("distributionSide"), "target side"));
            String namespace = target.get("runtimeNamespace") instanceof String
                ? emptyToNull((String) target.get("runtimeNamespace")) : null;
            int javaFeature = number(info.get("javaFeature"), "target Java feature");
            return new RuntimeTarget(version, loader, side, namespace, javaFeature);
        }

        @Override
        public String toString() {
            return minecraftVersion + '/' + loader + '/' + side + '/'
                + (runtimeNamespace == null ? "<unknown-namespace>" : runtimeNamespace)
                + " on Java " + javaFeature;
        }
    }

    private static String normalizeLoader(String value) {
        String result = normalized(value, "loader").toLowerCase(Locale.ROOT);
        return "none".equals(result) ? "vanilla" : result;
    }

    private static String normalizeSide(String value) {
        String result = normalized(value, "side").toLowerCase(Locale.ROOT);
        return "dedicated-server".equals(result) ? "server" : result;
    }

    private static String normalized(String value, String label) {
        if (value == null || value.trim().isEmpty() || value.length() > 512) {
            throw new IllegalArgumentException(label + " is empty or too long");
        }
        return value.trim();
    }

    private static String emptyToNull(String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }
}
