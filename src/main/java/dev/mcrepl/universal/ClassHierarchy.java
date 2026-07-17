package dev.mcrepl.universal;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.ClassReader;

/** Namespace-specific superclass/interface graph for inherited member remapping. */
final class ClassHierarchy {
    private final Map<String, List<String>> parents = new LinkedHashMap<String, List<String>>();

    void add(byte[] classBytes) {
        ClassReader reader = new ClassReader(classBytes);
        List<String> direct = new ArrayList<String>();
        if (reader.getSuperName() != null) direct.add(reader.getSuperName());
        Collections.addAll(direct, reader.getInterfaces());
        parents.put(reader.getClassName(), Collections.unmodifiableList(direct));
    }

    void addAll(Collection<byte[]> classes) {
        for (byte[] bytes : classes) add(bytes);
    }

    void merge(ClassHierarchy other) {
        parents.putAll(other.parents);
    }

    List<String> searchOrder(String owner) {
        List<String> result = new ArrayList<String>();
        ArrayDeque<String> queue = new ArrayDeque<String>();
        Set<String> seen = new HashSet<String>();
        queue.add(owner);
        while (!queue.isEmpty() && result.size() < 4096) {
            String current = queue.removeFirst();
            if (!seen.add(current)) continue;
            result.add(current);
            List<String> direct = parents.get(current);
            if (direct != null) queue.addAll(direct);
        }
        return result;
    }

    List<List<String>> searchLevels(String owner) {
        List<List<String>> levels = new ArrayList<List<String>>();
        List<String> current = Collections.singletonList(owner);
        Set<String> seen = new HashSet<String>();
        int visited = 0;
        while (!current.isEmpty() && visited < 4096) {
            List<String> level = new ArrayList<String>();
            List<String> next = new ArrayList<String>();
            for (String candidate : current) {
                if (!seen.add(candidate)) continue;
                level.add(candidate);
                visited++;
                List<String> direct = parents.get(candidate);
                if (direct != null) next.addAll(direct);
            }
            if (!level.isEmpty()) levels.add(level);
            current = next;
        }
        return levels;
    }

    static ClassHierarchy fromJar(File jar) throws IOException {
        ClassHierarchy result = new ClassHierarchy();
        ZipFile zip = new ZipFile(jar);
        try {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".class")) continue;
                InputStream input = zip.getInputStream(entry);
                try {
                    result.add(readAll(input, SubmissionArchive.MAX_CLASS_BYTES));
                } finally {
                    input.close();
                }
            }
        } finally {
            zip.close();
        }
        return result;
    }

    private static byte[] readAll(InputStream input, int maximum) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (output.size() > maximum - read) throw new IOException("class entry exceeds " + maximum + " bytes");
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }
}
