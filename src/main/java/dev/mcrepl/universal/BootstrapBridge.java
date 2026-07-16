package dev.mcrepl.universal;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.util.jar.JarFile;

/** Installs only the tiny JDK-only hook bridge into bootstrap visibility. */
final class BootstrapBridge {
    private static final String RESOURCE = "/META-INF/mcrepl/hook-bridge.jar";
    private static final String BRIDGE_CLASS = "dev.mcrepl.universal.hook.HookBridge";
    private static JarFile bridgeJar;

    private BootstrapBridge() {}

    static synchronized void install(Instrumentation instrumentation) throws Exception {
        if (bridgeJar != null) return;
        InputStream input = BootstrapBridge.class.getResourceAsStream(RESOURCE);
        if (input == null) throw new IllegalStateException("missing nested bootstrap bridge " + RESOURCE);
        File extracted = File.createTempFile("universal-mcrepl-hook-bridge-", ".jar");
        extracted.deleteOnExit();
        try {
            FileOutputStream output = new FileOutputStream(extracted);
            try {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            } finally {
                output.close();
            }
        } finally {
            input.close();
        }

        JarFile opened = new JarFile(extracted);
        try {
            instrumentation.appendToBootstrapClassLoaderSearch(opened);
            Class<?> bridge = Class.forName(BRIDGE_CLASS, true, null);
            if (bridge.getClassLoader() != null) {
                throw new IllegalStateException("hook bridge was not defined by the bootstrap loader");
            }
            bridgeJar = opened;
        } catch (Throwable failure) {
            opened.close();
            throw failure;
        }
    }
}
