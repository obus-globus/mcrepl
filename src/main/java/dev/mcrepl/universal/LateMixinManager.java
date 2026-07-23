package dev.mcrepl.universal;

import dev.mcrepl.api.mixin.At;
import dev.mcrepl.api.mixin.Inject;
import dev.mcrepl.api.mixin.Mixin;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** General reversible post-load-safe Mixin subset used by submitted REPLs. */
final class LateMixinManager {
    private static final String BRIDGE_OWNER = "dev/mcrepl/universal/hook/HookBridge";
    private static final String BRIDGE_METHOD = "bootstrap";
    private static final String BRIDGE_DESCRIPTOR = "(Ljava/lang/invoke/MethodHandles$Lookup;"
        + "Ljava/lang/String;Ljava/lang/invoke/MethodType;I)Ljava/lang/invoke/CallSite;";
    private static final Handle BRIDGE_BOOTSTRAP = new Handle(
        Opcodes.H_INVOKESTATIC, BRIDGE_OWNER, BRIDGE_METHOD, BRIDGE_DESCRIPTOR, false);

    private final Control control;
    private final LateMixinDispatcher dispatcher = new LateMixinDispatcher();
    private final AtomicInteger nextHookId = new AtomicInteger(1000);
    private final Map<String, Transaction> transactions = new LinkedHashMap<String, Transaction>();

    LateMixinManager(Control control) {
        this.control = control;
    }

    synchronized Object stage(Class<?>... definitions) {
        Parsed parsed = parse(definitions, false);
        return report("staged", parsed, null);
    }

    synchronized Object installPrepared(String ownerId, Class<?>... definitions) throws Exception {
        if (ownerId == null || ownerId.isEmpty()) {
            throw new IllegalArgumentException("Mixin installation owner is absent");
        }
        Parsed parsed = parse(definitions, true);
        String transactionKey = transactionKey(ownerId, parsed.logicalKey);
        if (transactions.containsKey(transactionKey)) {
            throw new IllegalStateException("Mixin definitions are already installed by "
                + ownerId + ": " + parsed.logicalKey);
        }
        Transaction installed = install(ownerId, transactionKey, parsed);
        transactions.put(transactionKey, installed);
        return report("installed", parsed, installed);
    }

    synchronized boolean hasOwner(String ownerId) {
        for (Transaction transaction : transactions.values()) {
            if (transaction.ownerId.equals(ownerId)) return true;
        }
        return false;
    }

    synchronized void removeOwner(String ownerId) throws Exception {
        List<Transaction> owned = new ArrayList<Transaction>();
        for (Transaction transaction : transactions.values()) {
            if (transaction.ownerId.equals(ownerId)) owned.add(transaction);
        }
        Collections.reverse(owned);
        Throwable failure = null;
        for (Transaction transaction : owned) {
            try {
                removeTransaction(transaction);
            } catch (Throwable removalFailure) {
                if (failure == null) failure = removalFailure;
                else failure.addSuppressed(removalFailure);
            }
        }
        if (failure instanceof Exception) throw (Exception) failure;
        if (failure instanceof Error) throw (Error) failure;
        if (failure != null) {
            throw new IllegalStateException("failed to remove Mixin transactions owned by " + ownerId, failure);
        }
    }

    synchronized boolean stopAll() {
        List<Transaction> installed = new ArrayList<Transaction>(transactions.values());
        Collections.reverse(installed);
        boolean restored = true;
        for (Transaction transaction : installed) {
            try {
                removeTransaction(transaction);
            } catch (Throwable failure) {
                restored = false;
                System.err.println("[mcrepl] failed to restore Mixin-style transaction "
                    + transaction.logicalKey + ": " + failure);
            }
        }
        if (restored) dispatcher.close();
        return restored;
    }

    synchronized Map<String, Object> snapshot() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("api", Integer.valueOf(ExecutionRequirements.MIXIN_API_VERSION));
        result.put("transactions", Integer.valueOf(transactions.size()));
        List<Object> rows = new ArrayList<Object>();
        for (Transaction transaction : transactions.values()) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("owner", transaction.ownerId);
            row.put("key", transaction.logicalKey);
            row.put("signature", transaction.signature);
            row.put("hooks", Integer.valueOf(transaction.hooks.size()));
            row.put("targets", Integer.valueOf(transaction.targets.size()));
            rows.add(row);
        }
        result.put("installed", rows);
        return result;
    }

    private Parsed parse(Class<?>[] supplied, boolean allocateHookIds) {
        if (supplied == null || supplied.length == 0) {
            throw new IllegalArgumentException("at least one @Mixin definition is required");
        }
        List<Class<?>> definitions = new ArrayList<Class<?>>(Arrays.asList(supplied.clone()));
        Collections.sort(definitions, new Comparator<Class<?>>() {
            @Override
            public int compare(Class<?> left, Class<?> right) {
                return left.getName().compareTo(right.getName());
            }
        });
        List<Hook> hooks = new ArrayList<Hook>();
        StringBuilder logical = new StringBuilder();
        StringBuilder signature = new StringBuilder();
        for (Class<?> definition : definitions) {
            if (definition == null) throw new IllegalArgumentException("@Mixin definition is null");
            if (logical.length() != 0) logical.append(';');
            logical.append(definition.getName());
            Mixin mixin = definition.getAnnotation(Mixin.class);
            if (mixin == null) throw new IllegalArgumentException(definition.getName() + " has no @Mixin");
            Class<?> target = mixin.value();
            Method[] methods = definition.getDeclaredMethods();
            Arrays.sort(methods, new Comparator<Method>() {
                @Override
                public int compare(Method left, Method right) {
                    int name = left.getName().compareTo(right.getName());
                    return name != 0 ? name
                        : Type.getMethodDescriptor(left).compareTo(Type.getMethodDescriptor(right));
                }
            });
            int found = 0;
            for (Method handler : methods) {
                Inject inject = handler.getAnnotation(Inject.class);
                if (inject == null) continue;
                found++;
                Hook hook = validate(
                    target, handler, inject, allocateHookIds ? nextHookId.getAndIncrement() : 0);
                hooks.add(hook);
                signature.append('|').append(hook.signature());
            }
            if (found == 0) throw new IllegalArgumentException(definition.getName() + " declares no @Inject handlers");
        }
        return new Parsed(logical.toString(), signature.toString(), hooks);
    }

    private Hook validate(Class<?> target, Method handler, Inject inject, int hookId) {
        int access = handler.getModifiers();
        if (!Modifier.isStatic(access) || handler.getReturnType() != Void.TYPE) {
            throw new IllegalArgumentException(handler + " must be static and return void");
        }
        Class<?>[] handlerArguments = handler.getParameterTypes();
        if (handlerArguments.length == 0 || handlerArguments[0] != target) {
            throw new IllegalArgumentException(handler + " must receive " + target.getName()
                + " as its first parameter");
        }
        Class<?>[] targetArguments = Arrays.copyOfRange(handlerArguments, 1, handlerArguments.length);
        Method targetMethod;
        try {
            targetMethod = target.getDeclaredMethod(inject.method(), targetArguments);
        } catch (NoSuchMethodException missing) {
            throw new IllegalArgumentException("target method is absent: " + target.getName() + '#'
                + inject.method() + Arrays.toString(targetArguments), missing);
        }
        int targetAccess = targetMethod.getModifiers();
        if (Modifier.isStatic(targetAccess) || Modifier.isAbstract(targetAccess)
            || Modifier.isNative(targetAccess) || targetMethod.getReturnType() != Void.TYPE) {
            throw new IllegalArgumentException("initial mcREPL @Inject requires a concrete instance void method: "
                + targetMethod);
        }
        At at = inject.at();
        String point = at == null ? "" : at.value().trim().toUpperCase(java.util.Locale.ROOT);
        if (!"HEAD".equals(point) && !"TAIL".equals(point)) {
            throw new IllegalArgumentException("unsupported mcREPL @At(" + point + ") on " + handler);
        }
        try {
            handler.setAccessible(true);
        } catch (RuntimeException inaccessible) {
            throw new IllegalArgumentException("cannot make Mixin handler accessible: " + handler, inaccessible);
        }
        return new Hook(hookId, handler.getDeclaringClass(), target,
            targetMethod, handler, point);
    }

    private Transaction install(String ownerId, String transactionKey, Parsed parsed) throws Exception {
        Instrumentation instrumentation = control.instrumentation();
        if (instrumentation == null) {
            throw new IllegalStateException("post-load Mixins require Instrumentation; attach the mcREPL agent");
        }
        if (!instrumentation.isRetransformClassesSupported()) {
            throw new IllegalStateException("target JVM does not support class retransformation");
        }
        dispatcher.installRendezvous();
        BootstrapBridge.install(instrumentation);

        IdentityHashMap<Class<?>, List<Hook>> byTarget = group(parsed.hooks);
        Class<?>[] targets = byTarget.keySet().toArray(new Class<?>[byTarget.size()]);
        Arrays.sort(targets, new Comparator<Class<?>>() {
            @Override
            public int compare(Class<?> left, Class<?> right) {
                return left.getName().compareTo(right.getName());
            }
        });
        for (Class<?> target : targets) {
            if (!instrumentation.isModifiableClass(target)) {
                throw new IllegalStateException("Mixin target is not modifiable: " + target.getName());
            }
        }
        Map<Class<?>, byte[]> baselines = capture(instrumentation, targets);
        for (Class<?> target : targets) {
            byte[] output = transform(baselines.get(target), byTarget.get(target));
            StructuralVerifier.verifyMethodBodyOnly(baselines.get(target), output, Opcodes.V1_7);
        }

        TransactionTransformer transformer = new TransactionTransformer(byTarget);
        List<Hook> registered = new ArrayList<Hook>();
        boolean transformerAdded = false;
        try {
            for (Hook hook : parsed.hooks) {
                dispatcher.register(hook.id, hook.handler);
                registered.add(hook);
            }
            instrumentation.addTransformer(transformer, true);
            transformerAdded = true;
            instrumentation.retransformClasses(targets);
            transformer.requireSuccess(targets);
            return new Transaction(ownerId, transactionKey, parsed.logicalKey, parsed.signature, parsed.hooks,
                Arrays.asList(targets), instrumentation, transformer, true);
        } catch (Throwable publicationFailure) {
            Throwable restorationFailure = null;
            boolean transformerRegistered = transformerAdded;
            if (transformerAdded) {
                if (!instrumentation.removeTransformer(transformer)) {
                    restorationFailure = new IllegalStateException(
                        "Instrumentation did not remove failed Mixin-style transformer " + parsed.logicalKey);
                } else {
                    transformerRegistered = false;
                    try {
                        instrumentation.retransformClasses(targets);
                    } catch (Throwable failedRetransform) {
                        restorationFailure = failedRetransform;
                        try {
                            transformer.beginPass();
                            instrumentation.addTransformer(transformer, true);
                            transformerRegistered = true;
                            instrumentation.retransformClasses(targets);
                            transformer.requireSuccess(targets);
                        } catch (Throwable failedRestage) {
                            failedRetransform.addSuppressed(failedRestage);
                        }
                    }
                }
            }
            if (restorationFailure != null) {
                transactions.put(transactionKey, new Transaction(
                    ownerId,
                    transactionKey,
                    parsed.logicalKey,
                    parsed.signature,
                    parsed.hooks,
                    Arrays.asList(targets),
                    instrumentation,
                    transformer,
                    transformerRegistered));
            } else {
                for (Hook hook : registered) dispatcher.unregister(hook.id);
            }
            if (restorationFailure != null) {
                publicationFailure.addSuppressed(restorationFailure);
                throw new IllegalStateException("failed to install Mixin-style transaction "
                    + parsed.logicalKey + " and failed to restore its targets", publicationFailure);
            }
            if (publicationFailure instanceof Exception) throw (Exception) publicationFailure;
            if (publicationFailure instanceof Error) throw (Error) publicationFailure;
            throw new IllegalStateException("failed to install Mixin-style transaction "
                + parsed.logicalKey, publicationFailure);
        }
    }

    private void removeTransaction(Transaction transaction) throws Exception {
        if (transaction.transformerRegistered) {
            if (!transaction.instrumentation.removeTransformer(transaction.transformer)) {
                throw new IllegalStateException("Instrumentation did not remove Mixin-style transformer "
                    + transaction.logicalKey);
            }
            transaction.transformerRegistered = false;
        }
        Class<?>[] targets = transaction.targets.toArray(new Class<?>[transaction.targets.size()]);
        try {
            transaction.instrumentation.retransformClasses(targets);
            Map<Class<?>, byte[]> restored = capture(transaction.instrumentation, targets);
            for (byte[] bytes : restored.values()) {
                for (Hook hook : transaction.hooks) {
                    if (containsHook(bytes, hook.id)) {
                        throw new IllegalStateException("hook " + hook.id
                            + " remains after transformer removal");
                    }
                }
            }
        } catch (Throwable restorationFailure) {
            try {
                transaction.transformer.beginPass();
                transaction.instrumentation.addTransformer(transaction.transformer, true);
                transaction.transformerRegistered = true;
                transaction.instrumentation.retransformClasses(targets);
                transaction.transformer.requireSuccess(targets);
            } catch (Throwable rollbackFailure) {
                restorationFailure.addSuppressed(rollbackFailure);
                throw new IllegalStateException("failed to remove Mixin-style transaction "
                    + transaction.logicalKey + " and failed to restore it", restorationFailure);
            }
            throw new IllegalStateException("failed to remove Mixin-style transaction "
                + transaction.logicalKey + "; the transaction was restored", restorationFailure);
        }
        for (Hook hook : transaction.hooks) dispatcher.unregister(hook.id);
        transactions.remove(transaction.transactionKey);
    }

    private static IdentityHashMap<Class<?>, List<Hook>> group(List<Hook> hooks) {
        IdentityHashMap<Class<?>, List<Hook>> result = new IdentityHashMap<Class<?>, List<Hook>>();
        for (Hook hook : hooks) {
            List<Hook> targetHooks = result.get(hook.target);
            if (targetHooks == null) {
                targetHooks = new ArrayList<Hook>();
                result.put(hook.target, targetHooks);
            }
            targetHooks.add(hook);
        }
        return result;
    }

    private static Map<Class<?>, byte[]> capture(
        Instrumentation instrumentation,
        final Class<?>[] targets) throws Exception {
        final IdentityHashMap<Class<?>, byte[]> captured = new IdentityHashMap<Class<?>, byte[]>();
        final IdentityHashMap<Class<?>, Boolean> wanted = new IdentityHashMap<Class<?>, Boolean>();
        for (Class<?> target : targets) wanted.put(target, Boolean.TRUE);
        ClassFileTransformer capture = new ClassFileTransformer() {
            @Override
            public byte[] transform(
                ClassLoader loader,
                String className,
                Class<?> classBeingRedefined,
                ProtectionDomain protectionDomain,
                byte[] classfileBuffer) {
                if (wanted.containsKey(classBeingRedefined) && classfileBuffer != null) {
                    captured.put(classBeingRedefined, classfileBuffer.clone());
                }
                return null;
            }
        };
        instrumentation.addTransformer(capture, true);
        try {
            instrumentation.retransformClasses(targets);
        } finally {
            instrumentation.removeTransformer(capture);
        }
        for (Class<?> target : targets) {
            if (!captured.containsKey(target)) {
                throw new IllegalStateException("Instrumentation exposed no bytes for " + target.getName());
            }
        }
        return captured;
    }

    private static byte[] transform(byte[] input, final List<Hook> hooks) {
        final Map<String, Integer> originalMaxLocals = tailMaxLocals(input, hooks);
        final boolean[] found = new boolean[hooks.size()];
        ClassReader reader = new ClassReader(input);
        ClassLoader targetLoader = hooks.get(0).target.getClassLoader();
        final boolean upgradeVersion = classMajor(input) < Opcodes.V1_7;
        final boolean recomputeFrames = upgradeVersion || !originalMaxLocals.isEmpty();
        ClassWriter writer = !recomputeFrames
            ? new ClassWriter(reader, ClassWriter.COMPUTE_MAXS)
            : new LoaderAwareClassWriter(reader, targetLoader);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public void visit(
                int version,
                int access,
                String name,
                String signature,
                String superName,
                String[] interfaces) {
                super.visit(Math.max(version, Opcodes.V1_7), access, name, signature, superName, interfaces);
            }

            @Override
            public MethodVisitor visitMethod(
                int access,
                String name,
                String descriptor,
                String signature,
                String[] exceptions) {
                MethodVisitor downstream = super.visitMethod(access, name, descriptor, signature, exceptions);
                final List<Hook> matching = new ArrayList<Hook>();
                for (int index = 0; index < hooks.size(); index++) {
                    Hook hook = hooks.get(index);
                    if (hook.targetMethod.getName().equals(name)
                        && Type.getMethodDescriptor(hook.targetMethod).equals(descriptor)) {
                        matching.add(hook);
                        found[index] = true;
                    }
                }
                if (matching.isEmpty()) return downstream;
                final List<Hook> tail = new ArrayList<Hook>();
                for (Hook hook : matching) if ("TAIL".equals(hook.at)) tail.add(hook);
                final Integer capturedArgumentsLocal = tail.isEmpty()
                    ? null : originalMaxLocals.get(methodKey(name, descriptor));
                if (!tail.isEmpty() && capturedArgumentsLocal == null) {
                    throw new IllegalStateException("target method exposed no max-locals metadata: "
                        + name + descriptor);
                }
                return new MethodVisitor(Opcodes.ASM9, downstream) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        if (capturedArgumentsLocal != null) {
                            copyArguments(
                                this.mv,
                                tail.get(0).handler.getParameterTypes(),
                                capturedArgumentsLocal.intValue());
                        }
                        for (Hook hook : matching) if ("HEAD".equals(hook.at)) emit(this.mv, hook);
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        if (opcode == Opcodes.RETURN) {
                            for (Hook hook : tail) {
                                emitCaptured(this.mv, hook, capturedArgumentsLocal.intValue());
                            }
                        }
                        super.visitInsn(opcode);
                    }
                };
            }
        }, recomputeFrames ? ClassReader.SKIP_FRAMES : 0);
        for (int index = 0; index < found.length; index++) {
            if (!found[index]) throw new IllegalStateException("target method disappeared: " + hooks.get(index));
        }
        return writer.toByteArray();
    }

    private static void emit(MethodVisitor visitor, Hook hook) {
        emitArguments(visitor, hook.handler.getParameterTypes(), 0);
        visitor.visitInvokeDynamicInsn(
            "mcrepl$hook", Type.getMethodDescriptor(hook.handler), BRIDGE_BOOTSTRAP,
            Integer.valueOf(hook.id));
    }

    private static void emitCaptured(MethodVisitor visitor, Hook hook, int argumentsLocal) {
        emitArguments(visitor, hook.handler.getParameterTypes(), argumentsLocal);
        visitor.visitInvokeDynamicInsn(
            "mcrepl$hook", Type.getMethodDescriptor(hook.handler), BRIDGE_BOOTSTRAP,
            Integer.valueOf(hook.id));
    }

    private static void emitArguments(MethodVisitor visitor, Class<?>[] parameters, int firstLocal) {
        int local = firstLocal;
        for (Class<?> parameter : parameters) {
            Type type = Type.getType(parameter);
            visitor.visitVarInsn(type.getOpcode(Opcodes.ILOAD), local);
            local += type.getSize();
        }
    }

    private static void copyArguments(MethodVisitor visitor, Class<?>[] parameters, int firstCopyLocal) {
        int local = 0;
        int copy = firstCopyLocal;
        for (Class<?> parameter : parameters) {
            Type type = Type.getType(parameter);
            visitor.visitVarInsn(type.getOpcode(Opcodes.ILOAD), local);
            visitor.visitVarInsn(type.getOpcode(Opcodes.ISTORE), copy);
            local += type.getSize();
            copy += type.getSize();
        }
    }

    private static int classMajor(byte[] bytes) {
        return ((bytes[6] & 0xff) << 8) | (bytes[7] & 0xff);
    }

    private static Map<String, Integer> tailMaxLocals(byte[] input, List<Hook> hooks) {
        final Map<String, Integer> result = new LinkedHashMap<String, Integer>();
        final Map<String, Boolean> wanted = new LinkedHashMap<String, Boolean>();
        for (Hook hook : hooks) {
            if ("TAIL".equals(hook.at)) {
                wanted.put(methodKey(
                    hook.targetMethod.getName(), Type.getMethodDescriptor(hook.targetMethod)), Boolean.TRUE);
            }
        }
        if (wanted.isEmpty()) return result;
        new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access, final String name, final String descriptor,
                String signature, String[] exceptions) {
                final String key = methodKey(name, descriptor);
                if (!wanted.containsKey(key)) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMaxs(int maxStack, int maxLocals) {
                        result.put(key, Integer.valueOf(maxLocals));
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return result;
    }

    private static String methodKey(String name, String descriptor) {
        return name + descriptor;
    }

    private static boolean containsHook(byte[] bytes, final int hookId) {
        final boolean[] found = new boolean[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access, String name, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitInvokeDynamicInsn(
                        String name, String descriptor, Handle bootstrap, Object... arguments) {
                        if (BRIDGE_OWNER.equals(bootstrap.getOwner())
                            && BRIDGE_METHOD.equals(bootstrap.getName())
                            && BRIDGE_DESCRIPTOR.equals(bootstrap.getDesc())) {
                            for (Object argument : arguments) {
                                if (argument instanceof Integer
                                    && ((Integer) argument).intValue() == hookId) {
                                    found[0] = true;
                                }
                            }
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found[0];
    }

    private static Map<String, Object> report(String status, Parsed parsed, Transaction transaction) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("status", status);
        result.put("key", parsed.logicalKey);
        result.put("hooks", Integer.valueOf(transaction == null ? parsed.hooks.size() : transaction.hooks.size()));
        return result;
    }

    private static String transactionKey(String ownerId, String logicalKey) {
        return ownerId + '\u0000' + logicalKey;
    }

    private static final class Parsed {
        final String logicalKey;
        final String signature;
        final List<Hook> hooks;

        Parsed(String logicalKey, String signature, List<Hook> hooks) {
            this.logicalKey = logicalKey;
            this.signature = signature;
            this.hooks = hooks;
        }
    }

    private static final class Hook {
        final int id;
        final Class<?> definition;
        final Class<?> target;
        final Method targetMethod;
        final Method handler;
        final String at;

        Hook(int id, Class<?> definition, Class<?> target, Method targetMethod, Method handler, String at) {
            this.id = id;
            this.definition = definition;
            this.target = target;
            this.targetMethod = targetMethod;
            this.handler = handler;
            this.at = at;
        }

        String signature() {
            return definition.getName() + '>' + target.getName() + '#' + targetMethod.getName()
                + Type.getMethodDescriptor(targetMethod) + '@' + at + ':' + handler.getName()
                + Type.getMethodDescriptor(handler);
        }

        @Override
        public String toString() {
            return signature();
        }
    }

    private static final class Transaction {
        final String ownerId;
        final String transactionKey;
        final String logicalKey;
        final String signature;
        final List<Hook> hooks;
        final List<Class<?>> targets;
        final Instrumentation instrumentation;
        final TransactionTransformer transformer;
        boolean transformerRegistered;

        Transaction(
            String ownerId,
            String transactionKey,
            String logicalKey,
            String signature,
            List<Hook> hooks,
            List<Class<?>> targets,
            Instrumentation instrumentation,
            TransactionTransformer transformer,
            boolean transformerRegistered) {
            this.ownerId = ownerId;
            this.transactionKey = transactionKey;
            this.logicalKey = logicalKey;
            this.signature = signature;
            this.hooks = new ArrayList<Hook>(hooks);
            this.targets = new ArrayList<Class<?>>(targets);
            this.instrumentation = instrumentation;
            this.transformer = transformer;
            this.transformerRegistered = transformerRegistered;
        }
    }

    private static final class TransactionTransformer implements ClassFileTransformer {
        private final IdentityHashMap<Class<?>, List<Hook>> hooks;
        private final IdentityHashMap<Class<?>, byte[]> outputs = new IdentityHashMap<Class<?>, byte[]>();
        private volatile Throwable failure;

        TransactionTransformer(IdentityHashMap<Class<?>, List<Hook>> hooks) {
            this.hooks = hooks;
        }

        synchronized void beginPass() {
            outputs.clear();
            failure = null;
        }

        @Override
        public synchronized byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer) {
            List<Hook> matching = hooks.get(classBeingRedefined);
            if (matching == null || classfileBuffer == null) return null;
            try {
                byte[] output = LateMixinManager.transform(classfileBuffer, matching);
                StructuralVerifier.verifyMethodBodyOnly(classfileBuffer, output, Opcodes.V1_7);
                outputs.put(classBeingRedefined, output);
                return output;
            } catch (Throwable transformFailure) {
                failure = transformFailure;
                return null;
            }
        }

        synchronized void requireSuccess(Class<?>[] targets) {
            if (failure != null) throw new IllegalStateException("Mixin-style transform failed", failure);
            for (Class<?> target : targets) {
                if (!outputs.containsKey(target)) {
                    throw new IllegalStateException("Mixin-style transformer did not observe " + target.getName());
                }
            }
        }
    }

    private static final class LoaderAwareClassWriter extends ClassWriter {
        private final ClassLoader loader;

        LoaderAwareClassWriter(ClassReader reader, ClassLoader loader) {
            super(reader, ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
            this.loader = loader;
        }

        @Override
        protected String getCommonSuperClass(String leftName, String rightName) {
            try {
                Class<?> left = load(leftName);
                Class<?> right = load(rightName);
                if (left.isAssignableFrom(right)) return leftName;
                if (right.isAssignableFrom(left)) return rightName;
                if (left.isInterface() || right.isInterface()) return "java/lang/Object";
                do {
                    left = left.getSuperclass();
                } while (left != null && !left.isAssignableFrom(right));
                return left == null ? "java/lang/Object" : Type.getInternalName(left);
            } catch (Throwable failure) {
                throw new IllegalStateException("cannot resolve frame merge " + leftName
                    + " + " + rightName + " through " + loader, failure);
            }
        }

        private Class<?> load(String internalName) throws ClassNotFoundException {
            return Class.forName(internalName.replace('/', '.'), false, loader);
        }
    }
}
