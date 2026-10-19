package dev.mcrepl.universal;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.util.jar.JarFile;

/** Installs only the tiny JDK-only hook bridge into bootstrap visibility. */
final class BootstrapBridge {
    /** Internal name referenced by transformed bytecode; its ABI suffix is explained on the class. */
    static final String BRIDGE_OWNER = "dev/mcrepl/universal/hook/HookBridgeV2";
    private static final String BRIDGE_CLASS = BRIDGE_OWNER.replace('/', '.');
    private static final String RESOURCE = "/META-INF/mcrepl/hook-bridge.jar";
    private static JarFile bridgeJar;

    private BootstrapBridge() {}

    static synchronized void install(Instrumentation instrumentation) throws Exception {
        // A same-ABI bridge appended by an earlier core of this process is the same contract.
        if (bridgeJar != null || bootstrapDefines(BRIDGE_CLASS)) return;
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
            if (!bootstrapDefines(BRIDGE_CLASS)) {
                throw new IllegalStateException("hook bridge was not defined by the bootstrap loader");
            }
            bridgeJar = opened;
        } catch (Throwable failure) {
            opened.close();
            throw failure;
        }
    }

    private static boolean bootstrapDefines(String name) {
        try {
            Class.forName(name, true, null);
            return true;
        } catch (ClassNotFoundException absent) {
            return false;
        }
    }
}
