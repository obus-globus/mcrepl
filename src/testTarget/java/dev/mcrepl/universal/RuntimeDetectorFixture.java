package dev.mcrepl.universal;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Regression for loader-class precedence in mixed compatibility runtimes. */
public final class RuntimeDetectorFixture {
    private RuntimeDetectorFixture() {}

    public static void main(String[] arguments) {
        String loader = RuntimeDetector.observeLoaderClass("none", "net.minecraftforge.fml.ModList");
        check("forge".equals(loader), "Forge detection");
        loader = RuntimeDetector.observeLoaderClass(loader, "net.neoforged.fml.ModList");
        check("neoforge".equals(loader), "NeoForge overrides compatibility Forge classes");
        loader = RuntimeDetector.observeLoaderClass(loader, "net.minecraftforge.fml.loading.FMLLoader");
        check("neoforge".equals(loader), "Forge compatibility class cannot override NeoForge");
        loader = RuntimeDetector.observeLoaderClass(loader, "net.fabricmc.loader.api.FabricLoader");
        check("fabric".equals(loader), "Fabric precedence");
        check(RuntimeDetector.isFabricOnFmlBridgeClass("org.sinytra.connector.locator.ConnectorLocator"),
            "Connector bridge class");
        check(!RuntimeDetector.isFabricOnFmlBridgeClass("net.fabricmc.loader.api.FabricLoader"),
            "plain Fabric class is not a bridge");
        verifyConnectorKeepsForgeLoader();
        loader = RuntimeDetector.observeLoaderResource("forge", "neoforged_logo.png");
        check("neoforge".equals(loader), "historical NeoForge compatibility resource");
        verifyClientMainLoaderWinsOverAnalysisCopy();
        verifyNeoForgeDistAccessor();
        System.out.println("PASS: runtime loader detection precedence");
    }

    private static void verifyClientMainLoaderWinsOverAnalysisCopy() {
        FixtureLoader game = new FixtureLoader();
        Class<?> minecraft = game.define("net.minecraft.client.Minecraft");
        Class<?> clientMain = game.define("net.minecraft.client.main.Main");
        FixtureLoader analysis = new FixtureLoader();
        Class<?> copiedServer = analysis.define("net.minecraft.server.MinecraftServer");
        final Class<?>[] loaded = {minecraft, clientMain, copiedServer};
        Instrumentation instrumentation = (Instrumentation) Proxy.newProxyInstance(
            RuntimeDetectorFixture.class.getClassLoader(),
            new Class<?>[] {Instrumentation.class},
            new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] arguments) {
                    if ("getAllLoadedClasses".equals(method.getName())) return loaded.clone();
                    throw new UnsupportedOperationException(method.getName());
                }
            });
        check(RuntimeDetector.gameLoader(instrumentation) == game,
            "client launch loader outranks analysis copy");
    }

    /** A server that also loaded a client class is identified by FMLEnvironment, not by class names. */
    private static void verifyNeoForgeDistAccessor() {
        FixtureLoader game = new FixtureLoader();
        final Class<?>[] loaded = {
            game.define("net.minecraft.client.Minecraft"),
            game.define("net.minecraft.server.MinecraftServer"),
            game.define("net.neoforged.fml.loading.FMLEnvironment", "getDist", "DEDICATED_SERVER")
        };
        Object side = RuntimeDetector.detectCompact(instrumentation(loaded), null).get("side");
        check("server".equals(side), "NeoForge getDist() decides the side, got " + side);
    }

    private static Instrumentation instrumentation(final Class<?>[] loaded) {
        return (Instrumentation) Proxy.newProxyInstance(
            RuntimeDetectorFixture.class.getClassLoader(),
            new Class<?>[] {Instrumentation.class},
            new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] arguments) {
                    if ("getAllLoadedClasses".equals(method.getName())) return loaded.clone();
                    if (method.getReturnType() == boolean.class) return Boolean.FALSE;
                    return null;
                }
            });
    }

    private static void verifyConnectorKeepsForgeLoader() {
        FixtureLoader game = new FixtureLoader();
        final Class<?>[] loaded = {
            game.define("net.minecraft.client.Minecraft"),
            game.define("net.minecraftforge.fml.loading.FMLLoader"),
            game.define("net.fabricmc.loader.api.FabricLoader"),
            game.define("org.sinytra.connector.ConnectorUtil")
        };
        Object loader = RuntimeDetector.detectCompact(instrumentation(loaded), null).get("loader");
        check("forge".equals(loader), "Connector keeps Forge as the owning loader, got " + loader);
    }

    private static final class FixtureLoader extends ClassLoader {
        FixtureLoader() {
            super(null);
        }

        Class<?> define(String binaryName) {
            return define(binaryName, null, null);
        }

        /** Defines an empty class, optionally with one public static method returning a constant. */
        Class<?> define(String binaryName, String accessor, String constant) {
            String internalName = binaryName.replace('.', '/');
            ClassWriter writer = new ClassWriter(0);
            writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
            MethodVisitor constructor = writer.visitMethod(
                Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
            constructor.visitCode();
            constructor.visitVarInsn(Opcodes.ALOAD, 0);
            constructor.visitMethodInsn(
                Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
            constructor.visitInsn(Opcodes.RETURN);
            constructor.visitMaxs(1, 1);
            constructor.visitEnd();
            if (accessor != null) {
                MethodVisitor method = writer.visitMethod(
                    Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, accessor, "()Ljava/lang/Object;", null, null);
                method.visitCode();
                method.visitLdcInsn(constant);
                method.visitInsn(Opcodes.ARETURN);
                method.visitMaxs(1, 0);
                method.visitEnd();
            }
            writer.visitEnd();
            byte[] bytes = writer.toByteArray();
            return defineClass(binaryName, bytes, 0, bytes.length);
        }
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("failed: " + label);
    }
}
