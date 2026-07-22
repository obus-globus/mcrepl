package dev.mcrepl.universal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.List;
import java.util.regex.Pattern;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Developer utility for inspecting exact cached author-namespace APIs without launching Minecraft. */
public final class ClassApiInventory {
    private ClassApiInventory() {}

    public static void main(String[] arguments) throws Exception {
        if (arguments.length < 3) {
            throw new IllegalArgumentException(
                "usage: <version> <mapping> [--match=<regex>] <binary-class>...");
        }
        Pattern memberFilter = null;
        boolean printClasspath = true;
        for (String argument : arguments) {
            if (argument.startsWith("--match=")) {
                String expression = argument.substring("--match=".length()).replace(':', '|');
                memberFilter = Pattern.compile(expression, Pattern.CASE_INSENSITIVE);
            } else if ("--no-cp".equals(argument)) {
                printClasspath = false;
            }
        }
        for (String version : arguments[0].split("\\+")) {
            inspect(version, arguments[1], arguments, memberFilter, printClasspath);
        }
    }

    private static void inspect(
        String version,
        String mapping,
        String[] arguments,
        Pattern memberFilter,
        boolean printClasspath) throws Exception {
        ReleaseCatalog.Target selected = null;
        for (ReleaseCatalog.Target target : ReleaseCatalog.load().targets) {
            if (version.equals(target.minecraftVersion) && "vanilla".equals(target.loader)
                && "client".equals(target.side)) {
                selected = target;
                break;
            }
        }
        if (selected == null) throw new IllegalArgumentException("no Vanilla client target " + version);
        MappedSourceProvider.Resolution resolution = MappedSourceProvider.resolve(
            selected.targetInfo(), mapping, version,
            new ArtifactCache(ArtifactCache.defaultRoot()), true, false, false);
        System.out.println("TARGET " + selected.selector());
        if (printClasspath) {
            for (File entry : resolution.compileClasspath) System.out.println("CP " + entry);
        }
        for (int index = 2; index < arguments.length; index++) {
            if ("--no-cp".equals(arguments[index])) continue;
            if (arguments[index].startsWith("--match=")) {
                continue;
            }
            String name = arguments[index].replace('.', '/');
            byte[] bytes = find(name + ".class", resolution.compileClasspath);
            System.out.println("CLASS " + arguments[index] + (bytes == null ? " ABSENT" : ""));
            if (bytes == null) continue;
            final Pattern filter = memberFilter;
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public void visit(
                    int version, int access, String name, String signature, String superName, String[] interfaces) {
                    System.out.println("  extends " + superName + " access=" + access);
                }

                @Override
                public FieldVisitor visitField(
                    int access, String name, String descriptor, String signature, Object value) {
                    if (filter == null || filter.matcher(name + descriptor).find()) {
                        System.out.println("  F " + access + ' ' + name + ' ' + descriptor);
                    }
                    return null;
                }

                @Override
                public MethodVisitor visitMethod(
                    int access, String name, String descriptor, String signature, String[] exceptions) {
                    if (filter == null || filter.matcher(name + descriptor).find()) {
                        System.out.println("  M " + access + ' ' + name + descriptor);
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
    }

    private static byte[] find(String name, List<File> classpath) throws Exception {
        for (File entry : classpath) {
            if (entry.isDirectory()) {
                File file = new File(entry, name.replace('/', File.separatorChar));
                if (file.isFile()) return read(new FileInputStream(file));
            } else if (entry.isFile()) {
                JarFile jar = new JarFile(entry);
                try {
                    JarEntry found = jar.getJarEntry(name);
                    if (found != null) return read(jar.getInputStream(found));
                } finally {
                    jar.close();
                }
            }
        }
        return null;
    }

    private static byte[] read(InputStream input) throws Exception {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
            return output.toByteArray();
        } finally {
            input.close();
        }
    }
}
