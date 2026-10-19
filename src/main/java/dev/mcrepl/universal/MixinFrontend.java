package dev.mcrepl.universal;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** Adds the mcREPL-owned annotation/runtime API to user compilation without copying it into submissions. */
final class MixinFrontend {
    private static final String[] API_CLASSES = {
        "dev/mcrepl/api/ReplMode.class",
        "dev/mcrepl/api/mixin/At.class",
        "dev/mcrepl/api/mixin/Inject.class",
        "dev/mcrepl/api/mixin/Mixin.class",
        "dev/mcrepl/api/mixin/MixinService.class",
        "dev/mcrepl/api/mixin/Mixins.class",
        "dev/mcrepl/api/mixin/ModifyReturn.class",
        "dev/mcrepl/api/mixin/Redirect.class",
        "dev/mcrepl/api/mixin/Replace.class"
    };
    private static File compilerJar;

    private MixinFrontend() {}

    static void addCompilerClasspath(List<File> classpath) {
        try {
            File entry = compilerJar().getCanonicalFile();
            for (File existing : classpath) {
                if (entry.equals(existing.getCanonicalFile())) return;
            }
            classpath.add(entry);
        } catch (Exception failure) {
            throw new IllegalStateException("cannot expose mcREPL Mixin API to javac", failure);
        }
    }

    private static synchronized File compilerJar() throws Exception {
        if (compilerJar != null && compilerJar.isFile()) return compilerJar;
        File outputFile = File.createTempFile("mcrepl-mixin-api-", ".jar");
        outputFile.deleteOnExit();
        boolean complete = false;
        try {
            JarOutputStream output = new JarOutputStream(new FileOutputStream(outputFile));
            try {
                byte[] buffer = new byte[4096];
                for (String className : API_CLASSES) {
                    InputStream raw = MixinFrontend.class.getResourceAsStream('/' + className);
                    if (raw == null) throw new IllegalStateException("missing mcREPL API class " + className);
                    BufferedInputStream input = new BufferedInputStream(raw);
                    try {
                        JarEntry entry = new JarEntry(className);
                        entry.setTime(0L);
                        output.putNextEntry(entry);
                        int count;
                        while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
                        output.closeEntry();
                    } finally {
                        input.close();
                    }
                }
            } finally {
                output.close();
            }
            complete = true;
            compilerJar = outputFile;
            return outputFile;
        } finally {
            if (!complete) outputFile.delete();
        }
    }
}
