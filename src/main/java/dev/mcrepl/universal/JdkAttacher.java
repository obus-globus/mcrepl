package dev.mcrepl.universal;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** Reflective adapter for the optional JDK Attach API. This class has no static jdk.attach linkage. */
final class JdkAttacher {
    private static final String VIRTUAL_MACHINE = "com.sun.tools.attach.VirtualMachine";

    private JdkAttacher() {}

    static boolean isAvailable() {
        try {
            Class.forName(VIRTUAL_MACHINE, false, JdkAttacher.class.getClassLoader());
            return true;
        } catch (Throwable unavailable) {
            return false;
        }
    }

    static Properties systemProperties(String pid) throws Exception {
        Object machine = attach(pid);
        try {
            return (Properties) invokeVirtualMachine(machine, "getSystemProperties", new Class<?>[0]);
        } finally {
            detach(machine);
        }
    }

    static void loadAgent(String pid, File agentJar, String agentArguments) throws Exception {
        Object machine = attach(pid);
        try {
            invokeVirtualMachine(machine, "loadAgent", new Class<?>[] {String.class, String.class},
                agentJar.getCanonicalPath(), agentArguments == null ? "" : agentArguments);
        } finally {
            detach(machine);
        }
    }

    static Map<String, String> attachableJvms() throws Exception {
        Class<?> machineClass = Class.forName(VIRTUAL_MACHINE);
        Class<?> descriptorClass = Class.forName("com.sun.tools.attach.VirtualMachineDescriptor");
        Object listed = invokeStatic(machineClass, "list", new Class<?>[0]);
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (Object descriptor : (List<?>) listed) {
            String id = String.valueOf(invokeDeclared(descriptorClass, descriptor, "id", new Class<?>[0]));
            String displayName = String.valueOf(
                invokeDeclared(descriptorClass, descriptor, "displayName", new Class<?>[0]));
            result.put(id, displayName);
        }
        return result;
    }

    private static Object attach(String pid) throws Exception {
        Class<?> machineClass = Class.forName(VIRTUAL_MACHINE);
        return invokeStatic(machineClass, "attach", new Class<?>[] {String.class}, pid);
    }

    private static void detach(Object machine) {
        try {
            invokeVirtualMachine(machine, "detach", new Class<?>[0]);
        } catch (Throwable ignored) {}
    }

    private static Object invokeVirtualMachine(
        Object receiver,
        String name,
        Class<?>[] parameterTypes,
        Object... arguments)
        throws Exception {
        return invokeDeclared(Class.forName(VIRTUAL_MACHINE), receiver, name, parameterTypes, arguments);
    }

    private static Object invokeDeclared(
        Class<?> declaringType,
        Object receiver,
        String name,
        Class<?>[] parameterTypes,
        Object... arguments)
        throws Exception {
        Method method = declaringType.getMethod(name, parameterTypes);
        return invokeMethod(method, receiver, arguments);
    }

    private static Object invokeStatic(Class<?> type, String name, Class<?>[] parameterTypes, Object... arguments)
        throws Exception {
        Method method = type.getMethod(name, parameterTypes);
        return invokeMethod(method, null, arguments);
    }

    private static Object invokeMethod(Method method, Object receiver, Object... arguments) throws Exception {
        try {
            return method.invoke(receiver, arguments);
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException("attach operation failed", cause);
        }
    }
}
