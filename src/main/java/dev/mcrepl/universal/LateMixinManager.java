package dev.mcrepl.universal;

import dev.mcrepl.api.mixin.At;
import dev.mcrepl.api.mixin.Inject;
import dev.mcrepl.api.mixin.Mixin;
import dev.mcrepl.api.mixin.ModifyReturn;
import dev.mcrepl.api.mixin.Redirect;
import dev.mcrepl.api.mixin.Replace;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.TypePath;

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
        validateConflicts(parsed.hooks);
        Transaction installed = install(ownerId, transactionKey, parsed);
        transactions.put(transactionKey, installed);
        return report("installed", parsed, installed);
    }

    private void validateConflicts(List<Hook> proposed) {
        List<Hook> all = new ArrayList<Hook>();
        for (Transaction transaction : transactions.values()) all.addAll(transaction.hooks);
        for (Hook hook : proposed) {
            for (Hook previous : all) {
                if (sameTargetMethod(hook, previous)
                    && ("REPLACE".equals(hook.operation)
                        || "REPLACE".equals(previous.operation))) {
                    throw new IllegalStateException("@Replace exclusively owns "
                        + hook.target.getName() + '#' + hook.targetMethod.getName()
                        + Type.getMethodDescriptor(hook.targetMethod)
                        + "; conflicts with " + previous.signature());
                }
                if (sameRedirectSelection(hook, previous)) {
                    throw new IllegalStateException("@Redirect selection "
                        + hook.signature() + " conflicts with " + previous.signature());
                }
            }
            all.add(hook);
        }
    }

    private static boolean sameTargetMethod(Hook left, Hook right) {
        return left.target == right.target
            && left.targetMethod.getName().equals(right.targetMethod.getName())
            && Type.getMethodDescriptor(left.targetMethod)
                .equals(Type.getMethodDescriptor(right.targetMethod));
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
                Replace replace = handler.getAnnotation(Replace.class);
                ModifyReturn modifyReturn = handler.getAnnotation(ModifyReturn.class);
                Redirect redirect = handler.getAnnotation(Redirect.class);
                int operations = (inject == null ? 0 : 1)
                    + (replace == null ? 0 : 1)
                    + (modifyReturn == null ? 0 : 1)
                    + (redirect == null ? 0 : 1);
                if (operations == 0) continue;
                if (operations != 1) {
                    throw new IllegalArgumentException(
                        handler + " declares more than one mcREPL Mixin operation");
                }
                found++;
                int hookId = allocateHookIds ? nextHookId.getAndIncrement() : 0;
                Hook hook = inject != null
                    ? validateInject(target, handler, inject, hookId)
                    : replace != null
                        ? validateReplace(target, handler, replace, hookId)
                        : modifyReturn != null
                            ? validateModifyReturn(target, handler, modifyReturn, hookId)
                            : validateRedirect(target, handler, redirect, hookId);
                hooks.add(hook);
                signature.append('|').append(hook.signature());
            }
            if (found == 0) {
                throw new IllegalArgumentException(
                    definition.getName() + " declares no mcREPL Mixin handlers");
            }
        }
        validateInternalConflicts(hooks);
        return new Parsed(logical.toString(), signature.toString(), hooks);
    }

    private static void validateInternalConflicts(List<Hook> hooks) {
        for (int left = 0; left < hooks.size(); left++) {
            for (int right = 0; right < left; right++) {
                Hook one = hooks.get(left);
                Hook two = hooks.get(right);
                if (sameTargetMethod(one, two)
                    && ("REPLACE".equals(one.operation)
                        || "REPLACE".equals(two.operation))) {
                    throw new IllegalArgumentException(
                        "@Replace cannot compose with another hook on "
                            + one.target.getName() + '#' + one.targetMethod.getName()
                            + Type.getMethodDescriptor(one.targetMethod));
                }
                if (sameRedirectSelection(one, two)) {
                    throw new IllegalArgumentException("@Redirect selection "
                        + one.signature() + " conflicts with " + two.signature());
                }
            }
        }
    }

    private static boolean sameRedirectSelection(Hook left, Hook right) {
        if (!"REDIRECT".equals(left.operation)
            || !"REDIRECT".equals(right.operation)
            || !sameTargetMethod(left, right)
            || !left.at.equals(right.at)
            || !left.selectedOwner.equals(right.selectedOwner)
            || !left.selectedName.equals(right.selectedName)
            || !left.selectedDescriptor.equals(right.selectedDescriptor)
            || left.selectedStatic != right.selectedStatic) {
            return false;
        }
        return left.selectAll || right.selectAll
            || left.selectedOrdinal == right.selectedOrdinal;
    }

    private Hook validateInject(Class<?> target, Method handler, Inject inject, int hookId) {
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
        makeAccessible(handler);
        return new Hook(hookId, handler.getDeclaringClass(), target,
            targetMethod, handler, "INJECT", point);
    }

    private Hook validateReplace(Class<?> target, Method handler, Replace replace, int hookId) {
        requireStatic(handler);
        Method targetMethod = resolveTarget(
            target, handler, replace.method(), 0, false, replace.staticTarget());
        requireConcrete(targetMethod, "@Replace");
        if (handler.getReturnType() != targetMethod.getReturnType()) {
            throw new IllegalArgumentException(
                handler + " must return exactly " + targetMethod.getReturnType().getName());
        }
        makeAccessible(handler);
        return new Hook(hookId, handler.getDeclaringClass(), target,
            targetMethod, handler, "REPLACE", "");
    }

    private Hook validateModifyReturn(
        Class<?> target,
        Method handler,
        ModifyReturn modify,
        int hookId) {
        requireStatic(handler);
        if (handler.getReturnType() == Void.TYPE) {
            throw new IllegalArgumentException(handler
                + " cannot modify a void return; use @Inject(at=@At(\"TAIL\"))");
        }
        Class<?>[] parameters = handler.getParameterTypes();
        if (parameters.length == 0 || parameters[0] != handler.getReturnType()) {
            throw new IllegalArgumentException(handler
                + " must receive its exact return type as the first parameter");
        }
        Method targetMethod = resolveTarget(
            target, handler, modify.method(), 1, true, modify.staticTarget());
        requireConcrete(targetMethod, "@ModifyReturn");
        if (handler.getReturnType() != targetMethod.getReturnType()) {
            throw new IllegalArgumentException(
                handler + " must return exactly " + targetMethod.getReturnType().getName());
        }
        makeAccessible(handler);
        return new Hook(hookId, handler.getDeclaringClass(), target,
            targetMethod, handler, "MODIFY_RETURN", "TAIL");
    }

    private Hook validateRedirect(
        Class<?> target,
        Method handler,
        Redirect redirect,
        int hookId) {
        requireStatic(handler);
        Method targetMethod = resolveExactTarget(
            target, handler, redirect.method(), redirect.descriptor());
        requireConcrete(targetMethod, "@Redirect");
        At at = redirect.at();
        if (at == null) throw new IllegalArgumentException(handler + " has no @Redirect selector");
        String kind = at.value() == null ? ""
            : at.value().trim().toUpperCase(java.util.Locale.ROOT);
        if (!"INVOKE".equals(kind)
            && !"FIELD_GET".equals(kind)
            && !"FIELD_SET".equals(kind)
            && !"NEW".equals(kind)) {
            throw new IllegalArgumentException("unsupported mcREPL @Redirect @At(" + kind
                + ") on " + handler);
        }
        Class<?> owner = at.owner();
        if (owner == null || owner == Void.TYPE || owner.isPrimitive() || owner.isArray()) {
            throw new IllegalArgumentException(handler
                + " must select an object owner with @At(owner=...)");
        }
        String selectedName = at.name() == null ? "" : at.name().trim();
        if ("NEW".equals(kind)) {
            if (!selectedName.isEmpty() && !"<init>".equals(selectedName)) {
                throw new IllegalArgumentException(
                    handler + " must omit @At(name) for NEW or use <init>");
            }
            selectedName = "<init>";
        } else if (selectedName.isEmpty()) {
            throw new IllegalArgumentException(handler
                + " must select an operation name with @At(name=...)");
        }
        if ("INVOKE".equals(kind) && "<init>".equals(selectedName)) {
            throw new IllegalArgumentException(
                "constructor redirection requires the not-yet-supported NEW operation");
        }
        if (at.all() == (at.ordinal() >= 0)) {
            throw new IllegalArgumentException(handler
                + " must select exactly one of @At(ordinal>=0) or @At(all=true)");
        }
        Class<?>[] arguments = handler.getParameterTypes();
        boolean operationStatic = redirect.staticTarget()
            || arguments.length == 0 || arguments[0] != owner;
        String selectedDescriptor;
        if ("NEW".equals(kind)) {
            if (redirect.staticTarget()) {
                throw new IllegalArgumentException(
                    handler + " cannot use staticTarget for NEW");
            }
            if (handler.getReturnType() != owner) {
                throw new IllegalArgumentException(handler
                    + " must return exactly the constructed type " + owner.getName());
            }
            selectedDescriptor = Type.getMethodDescriptor(
                Type.VOID_TYPE, types(arguments));
            operationStatic = true;
        } else if ("INVOKE".equals(kind)) {
            int start = operationStatic ? 0 : 1;
            selectedDescriptor = Type.getMethodDescriptor(
                Type.getType(handler.getReturnType()),
                types(Arrays.copyOfRange(arguments, start, arguments.length)));
        } else if ("FIELD_GET".equals(kind)) {
            if (handler.getReturnType() == Void.TYPE
                || arguments.length != (operationStatic ? 0 : 1)) {
                throw new IllegalArgumentException(handler
                    + " must receive only the selected field owner, when non-static,"
                    + " and return the exact field type");
            }
            selectedDescriptor = Type.getDescriptor(handler.getReturnType());
        } else {
            if (handler.getReturnType() != Void.TYPE
                || arguments.length != (operationStatic ? 1 : 2)) {
                throw new IllegalArgumentException(handler
                    + " must receive the selected field owner, when non-static,"
                    + " followed by the exact field type and return void");
            }
            selectedDescriptor = Type.getDescriptor(arguments[arguments.length - 1]);
        }
        makeAccessible(handler);
        return new Hook(
            hookId,
            handler.getDeclaringClass(),
            target,
            targetMethod,
            handler,
            "REDIRECT",
            kind,
            Type.getInternalName(owner),
            selectedName,
            selectedDescriptor,
            operationStatic,
            at.ordinal(),
            at.all());
    }

    private static Type[] types(Class<?>[] classes) {
        Type[] result = new Type[classes.length];
        for (int index = 0; index < classes.length; index++) {
            result[index] = Type.getType(classes[index]);
        }
        return result;
    }

    private static Method resolveExactTarget(
        Class<?> target,
        Method handler,
        String methodName,
        String descriptor) {
        if (methodName == null || methodName.trim().isEmpty()) {
            throw new IllegalArgumentException(handler + " has an empty target method selector");
        }
        try {
            Type.getMethodType(descriptor);
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException(
                handler + " has an invalid target method descriptor " + descriptor, malformed);
        }
        Method match = null;
        for (Method candidate : target.getDeclaredMethods()) {
            if (methodName.equals(candidate.getName())
                && descriptor.equals(Type.getMethodDescriptor(candidate))) {
                if (match != null) {
                    throw new IllegalArgumentException("ambiguous target method selector: "
                        + target.getName() + '#' + methodName + descriptor);
                }
                match = candidate;
            }
        }
        if (match == null) {
            throw new IllegalArgumentException("target method is absent: "
                + target.getName() + '#' + methodName + descriptor);
        }
        return match;
    }

    private static Method resolveTarget(
        Class<?> target,
        Method handler,
        String methodName,
        int leadingHandlerArguments,
        boolean originalResultLeading,
        boolean staticTarget) {
        if (methodName == null || methodName.trim().isEmpty()) {
            throw new IllegalArgumentException(handler + " has an empty target method selector");
        }
        Class<?>[] handlerArguments = handler.getParameterTypes();
        List<Method> matches = new ArrayList<Method>();
        Class<?>[] staticArguments = Arrays.copyOfRange(
            handlerArguments, leadingHandlerArguments, handlerArguments.length);
        addTarget(matches, target, methodName, staticArguments, true);
        if (!staticTarget && handlerArguments.length > leadingHandlerArguments
            && handlerArguments[leadingHandlerArguments] == target) {
            Class<?>[] instanceArguments = Arrays.copyOfRange(
                handlerArguments, leadingHandlerArguments + 1, handlerArguments.length);
            addTarget(matches, target, methodName, instanceArguments, false);
        }
        if (matches.size() != 1) {
            throw new IllegalArgumentException("target method selector is "
                + (matches.isEmpty() ? "absent" : "ambiguous") + ": "
                + target.getName() + '#' + methodName + " for handler " + handler);
        }
        Method method = matches.get(0);
        if (originalResultLeading && method.getReturnType() != handlerArguments[0]) {
            throw new IllegalArgumentException(
                handler + " first parameter does not match target return type "
                    + method.getReturnType().getName());
        }
        return method;
    }

    private static void addTarget(
        List<Method> matches,
        Class<?> target,
        String name,
        Class<?>[] arguments,
        boolean requireStatic) {
        try {
            Method candidate = target.getDeclaredMethod(name, arguments);
            if (Modifier.isStatic(candidate.getModifiers()) == requireStatic
                && !matches.contains(candidate)) {
                matches.add(candidate);
            }
        } catch (NoSuchMethodException ignored) {
            // Candidate form is absent.
        }
    }

    private static void requireStatic(Method handler) {
        if (!Modifier.isStatic(handler.getModifiers())) {
            throw new IllegalArgumentException(handler + " must be static");
        }
    }

    private static void requireConcrete(Method method, String operation) {
        int access = method.getModifiers();
        if (Modifier.isAbstract(access) || Modifier.isNative(access)) {
            throw new IllegalArgumentException(operation
                + " requires a concrete target method: " + method);
        }
    }

    private static void makeAccessible(Method handler) {
        try {
            handler.setAccessible(true);
        } catch (RuntimeException inaccessible) {
            throw new IllegalArgumentException(
                "cannot make Mixin handler accessible: " + handler, inaccessible);
        }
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
                dispatcher.register(hook.id, hook.handler, hook.failureMode());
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
        final RedirectPlan redirectPlan = validateRedirectSelections(input, hooks);
        final Map<String, Integer> originalMaxLocals = captureMaxLocals(input, hooks);
        final boolean[] found = new boolean[hooks.size()];
        ClassReader reader = new ClassReader(input);
        ClassLoader targetLoader = hooks.get(0).target.getClassLoader();
        final boolean upgradeVersion = classMajor(input) < Opcodes.V1_7;
        boolean constructorRedirect = false;
        for (Hook hook : hooks) {
            constructorRedirect |= "REDIRECT".equals(hook.operation)
                && "NEW".equals(hook.at);
        }
        final boolean recomputeFrames =
            upgradeVersion || constructorRedirect || !originalMaxLocals.isEmpty();
        // A reader-backed writer copies unhooked methods verbatim. Below major 51 their frames may
        // be absent or stale because HotSpot fails over to the inference verifier, which major 51
        // forbids, so a promoted class re-emits every method with recomputed frames.
        ClassWriter writer = !recomputeFrames
            ? new ClassWriter(reader, ClassWriter.COMPUTE_MAXS)
            : new LoaderAwareClassWriter(upgradeVersion ? null : reader, targetLoader);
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
                Hook replacement = null;
                final List<Hook> captured = new ArrayList<Hook>();
                for (Hook hook : matching) {
                    if ("REPLACE".equals(hook.operation)) {
                        if (replacement != null) {
                            throw new IllegalStateException(
                                "multiple @Replace handlers reached " + name + descriptor);
                        }
                        replacement = hook;
                    }
                    if (hook.capturesContext()) captured.add(hook);
                }
                if (replacement != null) {
                    if (matching.size() != 1) {
                        throw new IllegalStateException(
                            "@Replace cannot compose with another hook on " + name + descriptor);
                    }
                    return replacement(downstream, replacement);
                }
                final Integer capturedArgumentsLocal = captured.isEmpty()
                    ? null : originalMaxLocals.get(methodKey(name, descriptor));
                if (!captured.isEmpty() && capturedArgumentsLocal == null) {
                    throw new IllegalStateException("target method exposed no max-locals metadata: "
                        + name + descriptor);
                }
                final IdentityHashMap<Hook, Integer> redirectOccurrences =
                    new IdentityHashMap<Hook, Integer>();
                final Map<String, Integer> allocationOccurrences =
                    new LinkedHashMap<String, Integer>();
                return new MethodVisitor(Opcodes.ASM9, downstream) {
                    private boolean suppressDuplicate;

                    private void requireNoPendingDuplicate() {
                        if (suppressDuplicate) {
                            throw new IllegalStateException(
                                "selected NEW is not followed immediately by DUP");
                        }
                    }

                    @Override
                    public void visitCode() {
                        super.visitCode();
                        if (capturedArgumentsLocal != null) {
                            copyArguments(
                                this.mv,
                                captured.get(0).contextTypes(),
                                capturedArgumentsLocal.intValue());
                        }
                        for (Hook hook : matching) {
                            if ("INJECT".equals(hook.operation) && "HEAD".equals(hook.at)) {
                                emit(this.mv, hook);
                            }
                        }
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        if (suppressDuplicate) {
                            if (opcode != Opcodes.DUP) {
                                throw new IllegalStateException(
                                    "selected NEW is not followed immediately by DUP");
                            }
                            suppressDuplicate = false;
                            return;
                        }
                        if (isReturn(opcode)) {
                            for (Hook hook : matching) {
                                if ("INJECT".equals(hook.operation) && "TAIL".equals(hook.at)) {
                                    emitCaptured(this.mv, hook, capturedArgumentsLocal.intValue());
                                } else if ("MODIFY_RETURN".equals(hook.operation)) {
                                    emitModifiedReturn(
                                        this.mv, hook, capturedArgumentsLocal.intValue());
                                }
                            }
                        }
                        super.visitInsn(opcode);
                    }

                    @Override
                    public void visitMethodInsn(
                        int opcode,
                        String owner,
                        String calledName,
                        String calledDescriptor,
                        boolean ownerInterface) {
                        requireNoPendingDuplicate();
                        Hook selectedNew = selectedNewRedirect(
                            matching,
                            redirectOccurrences,
                            redirectPlan,
                            opcode,
                            owner,
                            calledName,
                            calledDescriptor);
                        if (selectedNew != null) {
                            emitRedirect(this.mv, selectedNew);
                            return;
                        }
                        Hook selected = selectedRedirect(
                            matching,
                            redirectOccurrences,
                            opcode,
                            owner,
                            calledName,
                            calledDescriptor);
                        if (selected != null) {
                            emitRedirect(this.mv, selected);
                            return;
                        }
                        super.visitMethodInsn(
                            opcode, owner, calledName, calledDescriptor, ownerInterface);
                    }

                    @Override
                    public void visitFieldInsn(
                        int opcode,
                        String owner,
                        String fieldName,
                        String fieldDescriptor) {
                        requireNoPendingDuplicate();
                        Hook selected = selectedRedirect(
                            matching,
                            redirectOccurrences,
                            opcode,
                            owner,
                            fieldName,
                            fieldDescriptor);
                        if (selected != null) {
                            emitRedirect(this.mv, selected);
                            return;
                        }
                        super.visitFieldInsn(opcode, owner, fieldName, fieldDescriptor);
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String owner) {
                        requireNoPendingDuplicate();
                        if (opcode == Opcodes.NEW) {
                            Integer previous = allocationOccurrences.get(owner);
                            int occurrence = previous == null ? 0 : previous.intValue();
                            allocationOccurrences.put(owner, Integer.valueOf(occurrence + 1));
                            Hook selected = redirectPlan.selectedAllocation(
                                matching, owner, occurrence);
                            if (selected != null) {
                                suppressDuplicate = true;
                                return;
                            }
                        }
                        super.visitTypeInsn(opcode, owner);
                    }

                    @Override
                    public void visitIntInsn(int opcode, int operand) {
                        requireNoPendingDuplicate();
                        super.visitIntInsn(opcode, operand);
                    }

                    @Override
                    public void visitVarInsn(int opcode, int variable) {
                        requireNoPendingDuplicate();
                        super.visitVarInsn(opcode, variable);
                    }

                    @Override
                    public void visitInvokeDynamicInsn(
                        String name,
                        String descriptor,
                        Handle bootstrap,
                        Object... arguments) {
                        requireNoPendingDuplicate();
                        super.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
                    }

                    @Override
                    public void visitJumpInsn(int opcode, Label label) {
                        requireNoPendingDuplicate();
                        super.visitJumpInsn(opcode, label);
                    }

                    @Override
                    public void visitLdcInsn(Object value) {
                        requireNoPendingDuplicate();
                        super.visitLdcInsn(value);
                    }

                    @Override
                    public void visitIincInsn(int variable, int increment) {
                        requireNoPendingDuplicate();
                        super.visitIincInsn(variable, increment);
                    }

                    @Override
                    public void visitTableSwitchInsn(
                        int minimum,
                        int maximum,
                        Label fallback,
                        Label... labels) {
                        requireNoPendingDuplicate();
                        super.visitTableSwitchInsn(minimum, maximum, fallback, labels);
                    }

                    @Override
                    public void visitLookupSwitchInsn(
                        Label fallback,
                        int[] keys,
                        Label[] labels) {
                        requireNoPendingDuplicate();
                        super.visitLookupSwitchInsn(fallback, keys, labels);
                    }

                    @Override
                    public void visitMultiANewArrayInsn(String descriptor, int dimensions) {
                        requireNoPendingDuplicate();
                        super.visitMultiANewArrayInsn(descriptor, dimensions);
                    }
                };
            }
        }, recomputeFrames ? ClassReader.SKIP_FRAMES : 0);
        for (int index = 0; index < found.length; index++) {
            if (!found[index]) throw new IllegalStateException("target method disappeared: " + hooks.get(index));
        }
        return writer.toByteArray();
    }

    private static RedirectPlan validateRedirectSelections(byte[] input, final List<Hook> hooks) {
        final IdentityHashMap<Hook, Integer> counts = new IdentityHashMap<Hook, Integer>();
        final IdentityHashMap<Hook, List<NewMatch>> allocations =
            new IdentityHashMap<Hook, List<NewMatch>>();
        for (Hook hook : hooks) {
            if ("REDIRECT".equals(hook.operation)) {
                counts.put(hook, Integer.valueOf(0));
                if ("NEW".equals(hook.at)) {
                    allocations.put(hook, new ArrayList<NewMatch>());
                }
            }
        }
        if (counts.isEmpty()) return RedirectPlan.EMPTY;
        new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(
                int access,
                final String name,
                final String descriptor,
                String signature,
                String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    private final List<PendingNew> pending = new ArrayList<PendingNew>();
                    private final Map<String, Integer> ownerOrdinals =
                        new LinkedHashMap<String, Integer>();
                    private PendingNew awaitingDuplicate;

                    private void breakImmediateDuplicate() {
                        if (awaitingDuplicate != null) {
                            awaitingDuplicate.canonical = false;
                            awaitingDuplicate = null;
                        }
                    }

                    private void observe(
                        int opcode,
                        String owner,
                        String selectedName,
                        String selectedDescriptor) {
                        for (Hook hook : counts.keySet()) {
                            if (hook.targetMethod.getName().equals(name)
                                && Type.getMethodDescriptor(hook.targetMethod).equals(descriptor)
                                && matchesRedirect(
                                    hook, opcode, owner, selectedName, selectedDescriptor)) {
                                counts.put(
                                    hook, Integer.valueOf(counts.get(hook).intValue() + 1));
                            }
                        }
                    }

                    @Override
                    public void visitMethodInsn(
                        int opcode,
                        String owner,
                        String calledName,
                        String calledDescriptor,
                        boolean ownerInterface) {
                        breakImmediateDuplicate();
                        if (opcode == Opcodes.INVOKESPECIAL && "<init>".equals(calledName)) {
                            PendingNew allocation = removePending(owner);
                            if (allocation != null) {
                                for (Hook hook : allocations.keySet()) {
                                    if (hook.targetMethod.getName().equals(name)
                                        && Type.getMethodDescriptor(hook.targetMethod)
                                            .equals(descriptor)
                                        && hook.selectedOwner.equals(owner)
                                        && hook.selectedDescriptor.equals(calledDescriptor)) {
                                        int initializationOrdinal =
                                            counts.get(hook).intValue();
                                        allocations.get(hook).add(
                                            new NewMatch(
                                                allocation, initializationOrdinal));
                                        counts.put(
                                            hook,
                                            Integer.valueOf(initializationOrdinal + 1));
                                    }
                                }
                            }
                        }
                        observe(opcode, owner, calledName, calledDescriptor);
                    }

                    @Override
                    public void visitFieldInsn(
                        int opcode,
                        String owner,
                        String fieldName,
                        String fieldDescriptor) {
                        breakImmediateDuplicate();
                        observe(opcode, owner, fieldName, fieldDescriptor);
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String owner) {
                        breakImmediateDuplicate();
                        if (opcode != Opcodes.NEW) return;
                        Integer previous = ownerOrdinals.get(owner);
                        int ordinal = previous == null ? 0 : previous.intValue();
                        ownerOrdinals.put(owner, Integer.valueOf(ordinal + 1));
                        PendingNew allocation = new PendingNew(owner, ordinal);
                        pending.add(allocation);
                        awaitingDuplicate = allocation;
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        if (awaitingDuplicate != null) {
                            awaitingDuplicate.canonical = opcode == Opcodes.DUP;
                            awaitingDuplicate = null;
                        }
                    }

                    @Override public void visitIntInsn(int opcode, int operand) {
                        breakImmediateDuplicate();
                    }
                    @Override public void visitVarInsn(int opcode, int variable) {
                        breakImmediateDuplicate();
                    }
                    @Override public void visitInvokeDynamicInsn(
                        String name, String descriptor, Handle bootstrap, Object... arguments) {
                        breakImmediateDuplicate();
                    }
                    @Override public void visitJumpInsn(int opcode, Label label) {
                        breakImmediateDuplicate();
                    }
                    @Override public void visitLdcInsn(Object value) {
                        breakImmediateDuplicate();
                    }
                    @Override public void visitIincInsn(int variable, int increment) {
                        breakImmediateDuplicate();
                    }
                    @Override public void visitTableSwitchInsn(
                        int minimum, int maximum, Label fallback, Label... labels) {
                        breakImmediateDuplicate();
                    }
                    @Override public void visitLookupSwitchInsn(
                        Label fallback, int[] keys, Label[] labels) {
                        breakImmediateDuplicate();
                    }
                    @Override public void visitMultiANewArrayInsn(
                        String descriptor, int dimensions) {
                        breakImmediateDuplicate();
                    }

                    private PendingNew removePending(String owner) {
                        for (int index = pending.size() - 1; index >= 0; index--) {
                            PendingNew allocation = pending.get(index);
                            if (owner.equals(allocation.owner)) {
                                pending.remove(index);
                                return allocation;
                            }
                        }
                        return null;
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        IdentityHashMap<Hook, Set<Integer>> selectedAllocations =
            new IdentityHashMap<Hook, Set<Integer>>();
        IdentityHashMap<Hook, Set<Integer>> selectedInitializations =
            new IdentityHashMap<Hook, Set<Integer>>();
        for (Map.Entry<Hook, Integer> entry : counts.entrySet()) {
            Hook hook = entry.getKey();
            int count = entry.getValue().intValue();
            if (count == 0) {
                throw new IllegalArgumentException(
                    "@Redirect selector matched no instruction: " + hook.signature());
            }
            if (!hook.selectAll && hook.selectedOrdinal >= count) {
                throw new IllegalArgumentException("@Redirect ordinal "
                    + hook.selectedOrdinal + " is outside " + count
                    + " exact matches: " + hook.signature());
            }
            if ("NEW".equals(hook.at)) {
                List<NewMatch> matches =
                    new ArrayList<NewMatch>(allocations.get(hook));
                Collections.sort(matches, new Comparator<NewMatch>() {
                    @Override
                    public int compare(NewMatch left, NewMatch right) {
                        return left.allocation.ownerOrdinal - right.allocation.ownerOrdinal;
                    }
                });
                Set<Integer> selected = new HashSet<Integer>();
                Set<Integer> initializations = new HashSet<Integer>();
                for (int ordinal = 0; ordinal < matches.size(); ordinal++) {
                    if (!hook.selectAll && hook.selectedOrdinal != ordinal) continue;
                    PendingNew allocation = matches.get(ordinal).allocation;
                    if (!allocation.canonical) {
                        throw new IllegalArgumentException(
                            "@Redirect NEW requires an immediately duplicated canonical allocation: "
                                + hook.signature());
                    }
                    selected.add(Integer.valueOf(allocation.ownerOrdinal));
                    initializations.add(
                        Integer.valueOf(matches.get(ordinal).initializationOrdinal));
                }
                selectedAllocations.put(hook, selected);
                selectedInitializations.put(hook, initializations);
            }
        }
        return new RedirectPlan(selectedAllocations, selectedInitializations);
    }

    private static Hook selectedNewRedirect(
        List<Hook> hooks,
        IdentityHashMap<Hook, Integer> occurrences,
        RedirectPlan plan,
        int opcode,
        String owner,
        String selectedName,
        String selectedDescriptor) {
        if (opcode != Opcodes.INVOKESPECIAL || !"<init>".equals(selectedName)) return null;
        Hook selected = null;
        for (Hook hook : hooks) {
            if (!"REDIRECT".equals(hook.operation)
                || !"NEW".equals(hook.at)
                || !hook.selectedOwner.equals(owner)
                || !hook.selectedDescriptor.equals(selectedDescriptor)) {
                continue;
            }
            Integer previous = occurrences.get(hook);
            int occurrence = previous == null ? 0 : previous.intValue();
            occurrences.put(hook, Integer.valueOf(occurrence + 1));
            if (!plan.selectedInitialization(hook, occurrence)) continue;
            if (selected != null) {
                throw new IllegalStateException("overlapping @Redirect NEW selectors: "
                    + selected.signature() + " and " + hook.signature());
            }
            selected = hook;
        }
        return selected;
    }

    private static Hook selectedRedirect(
        List<Hook> hooks,
        IdentityHashMap<Hook, Integer> occurrences,
        int opcode,
        String owner,
        String selectedName,
        String selectedDescriptor) {
        Hook selected = null;
        for (Hook hook : hooks) {
            if (!matchesRedirect(hook, opcode, owner, selectedName, selectedDescriptor)) continue;
            Integer previous = occurrences.get(hook);
            int occurrence = previous == null ? 0 : previous.intValue();
            occurrences.put(hook, Integer.valueOf(occurrence + 1));
            if (!hook.selectAll && hook.selectedOrdinal != occurrence) continue;
            if (selected != null) {
                throw new IllegalStateException("overlapping @Redirect selectors: "
                    + selected.signature() + " and " + hook.signature());
            }
            selected = hook;
        }
        return selected;
    }

    private static boolean matchesRedirect(
        Hook hook,
        int opcode,
        String owner,
        String selectedName,
        String selectedDescriptor) {
        if (!"REDIRECT".equals(hook.operation)
            || !hook.selectedOwner.equals(owner)
            || !hook.selectedName.equals(selectedName)
            || !hook.selectedDescriptor.equals(selectedDescriptor)) {
            return false;
        }
        if ("INVOKE".equals(hook.at)) {
            return opcode >= Opcodes.INVOKEVIRTUAL && opcode <= Opcodes.INVOKEINTERFACE
                && (opcode == Opcodes.INVOKESTATIC) == hook.selectedStatic;
        }
        if ("FIELD_GET".equals(hook.at)) {
            return (opcode == Opcodes.GETSTATIC || opcode == Opcodes.GETFIELD)
                && (opcode == Opcodes.GETSTATIC) == hook.selectedStatic;
        }
        if ("FIELD_SET".equals(hook.at)) {
            return (opcode == Opcodes.PUTSTATIC || opcode == Opcodes.PUTFIELD)
                && (opcode == Opcodes.PUTSTATIC) == hook.selectedStatic;
        }
        return false;
    }

    private static MethodVisitor replacement(final MethodVisitor downstream, final Hook hook) {
        return new MethodVisitor(Opcodes.ASM9, downstream) {
            @Override
            public void visitCode() {
                downstream.visitCode();
                emitArguments(downstream, hook.handler.getParameterTypes(), 0);
                downstream.visitInvokeDynamicInsn(
                    "mcrepl$hook", Type.getMethodDescriptor(hook.handler), BRIDGE_BOOTSTRAP,
                    Integer.valueOf(hook.id));
                downstream.visitInsn(
                    Type.getType(hook.handler.getReturnType()).getOpcode(Opcodes.IRETURN));
            }

            @Override public void visitFrame(
                int type, int locals, Object[] local, int stack, Object[] values) {}
            @Override public void visitInsn(int opcode) {}
            @Override public void visitIntInsn(int opcode, int operand) {}
            @Override public void visitVarInsn(int opcode, int variable) {}
            @Override public void visitTypeInsn(int opcode, String type) {}
            @Override public void visitFieldInsn(
                int opcode, String owner, String name, String descriptor) {}
            @Override public void visitMethodInsn(
                int opcode, String owner, String name, String descriptor, boolean ownerInterface) {}
            @Override public void visitInvokeDynamicInsn(
                String name, String descriptor, Handle bootstrap, Object... arguments) {}
            @Override public void visitJumpInsn(int opcode, Label label) {}
            @Override public void visitLabel(Label label) {}
            @Override public void visitLdcInsn(Object value) {}
            @Override public void visitIincInsn(int variable, int increment) {}
            @Override public void visitTableSwitchInsn(
                int minimum, int maximum, Label fallback, Label... labels) {}
            @Override public void visitLookupSwitchInsn(
                Label fallback, int[] keys, Label[] labels) {}
            @Override public void visitMultiANewArrayInsn(String descriptor, int dimensions) {}
            @Override public AnnotationVisitor visitInsnAnnotation(
                int typeReference, TypePath typePath, String descriptor, boolean visible) {
                return null;
            }
            @Override public void visitAttribute(Attribute attribute) {
                if (!attribute.isCodeAttribute()) downstream.visitAttribute(attribute);
            }
            @Override public void visitTryCatchBlock(
                Label start, Label end, Label handler, String type) {}
            @Override public AnnotationVisitor visitTryCatchAnnotation(
                int typeReference, TypePath typePath, String descriptor, boolean visible) {
                return null;
            }
            @Override public void visitLocalVariable(
                String name, String descriptor, String signature,
                Label start, Label end, int index) {}
            @Override public AnnotationVisitor visitLocalVariableAnnotation(
                int typeReference,
                TypePath typePath,
                Label[] start,
                Label[] end,
                int[] index,
                String descriptor,
                boolean visible) {
                return null;
            }
            @Override public void visitLineNumber(int line, Label start) {}

            @Override
            public void visitMaxs(int maximumStack, int maximumLocals) {
                downstream.visitMaxs(0, 0);
            }
        };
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

    private static void emitModifiedReturn(
        MethodVisitor visitor,
        Hook hook,
        int argumentsLocal) {
        emitArguments(visitor, hook.contextTypes(), argumentsLocal);
        visitor.visitInvokeDynamicInsn(
            "mcrepl$hook", Type.getMethodDescriptor(hook.handler), BRIDGE_BOOTSTRAP,
            Integer.valueOf(hook.id));
    }

    private static void emitRedirect(MethodVisitor visitor, Hook hook) {
        visitor.visitInvokeDynamicInsn(
            "mcrepl$hook", Type.getMethodDescriptor(hook.handler), BRIDGE_BOOTSTRAP,
            Integer.valueOf(hook.id));
    }

    private static boolean isReturn(int opcode) {
        return opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN;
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

    private static Map<String, Integer> captureMaxLocals(byte[] input, List<Hook> hooks) {
        final Map<String, Integer> result = new LinkedHashMap<String, Integer>();
        final Map<String, Boolean> wanted = new LinkedHashMap<String, Boolean>();
        for (Hook hook : hooks) {
            if (hook.capturesContext()) {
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

    private static final class RedirectPlan {
        static final RedirectPlan EMPTY =
            new RedirectPlan(
                new IdentityHashMap<Hook, Set<Integer>>(),
                new IdentityHashMap<Hook, Set<Integer>>());

        final IdentityHashMap<Hook, Set<Integer>> selectedAllocations;
        final IdentityHashMap<Hook, Set<Integer>> selectedInitializations;

        RedirectPlan(
            IdentityHashMap<Hook, Set<Integer>> selectedAllocations,
            IdentityHashMap<Hook, Set<Integer>> selectedInitializations) {
            this.selectedAllocations = selectedAllocations;
            this.selectedInitializations = selectedInitializations;
        }

        Hook selectedAllocation(List<Hook> hooks, String owner, int ownerOrdinal) {
            Hook selected = null;
            for (Hook hook : hooks) {
                if (!"REDIRECT".equals(hook.operation)
                    || !"NEW".equals(hook.at)
                    || !hook.selectedOwner.equals(owner)) {
                    continue;
                }
                Set<Integer> ordinals = selectedAllocations.get(hook);
                if (ordinals == null
                    || !ordinals.contains(Integer.valueOf(ownerOrdinal))) continue;
                if (selected != null) {
                    throw new IllegalStateException("overlapping @Redirect NEW allocations: "
                        + selected.signature() + " and " + hook.signature());
                }
                selected = hook;
            }
            return selected;
        }

        boolean selectedInitialization(Hook hook, int initializationOrdinal) {
            Set<Integer> selected = selectedInitializations.get(hook);
            return selected != null
                && selected.contains(Integer.valueOf(initializationOrdinal));
        }
    }

    private static final class PendingNew {
        final String owner;
        final int ownerOrdinal;
        boolean canonical;

        PendingNew(String owner, int ownerOrdinal) {
            this.owner = owner;
            this.ownerOrdinal = ownerOrdinal;
        }
    }

    private static final class NewMatch {
        final PendingNew allocation;
        final int initializationOrdinal;

        NewMatch(PendingNew allocation, int initializationOrdinal) {
            this.allocation = allocation;
            this.initializationOrdinal = initializationOrdinal;
        }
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
        final String operation;
        final String at;
        final String selectedOwner;
        final String selectedName;
        final String selectedDescriptor;
        final boolean selectedStatic;
        final int selectedOrdinal;
        final boolean selectAll;

        Hook(int id, Class<?> definition, Class<?> target, Method targetMethod, Method handler, String at) {
            this(id, definition, target, targetMethod, handler, "INJECT", at);
        }

        Hook(
            int id,
            Class<?> definition,
            Class<?> target,
            Method targetMethod,
            Method handler,
            String operation,
            String at) {
            this(
                id, definition, target, targetMethod, handler, operation, at,
                "", "", "", false, -1, false);
        }

        Hook(
            int id,
            Class<?> definition,
            Class<?> target,
            Method targetMethod,
            Method handler,
            String operation,
            String at,
            String selectedOwner,
            String selectedName,
            String selectedDescriptor,
            boolean selectedStatic,
            int selectedOrdinal,
            boolean selectAll) {
            this.id = id;
            this.definition = definition;
            this.target = target;
            this.targetMethod = targetMethod;
            this.handler = handler;
            this.operation = operation;
            this.at = at;
            this.selectedOwner = selectedOwner;
            this.selectedName = selectedName;
            this.selectedDescriptor = selectedDescriptor;
            this.selectedStatic = selectedStatic;
            this.selectedOrdinal = selectedOrdinal;
            this.selectAll = selectAll;
        }

        boolean capturesContext() {
            return ("INJECT".equals(operation) && "TAIL".equals(at))
                || "MODIFY_RETURN".equals(operation);
        }

        Class<?>[] contextTypes() {
            Class<?>[] parameters = handler.getParameterTypes();
            return "MODIFY_RETURN".equals(operation)
                ? Arrays.copyOfRange(parameters, 1, parameters.length)
                : parameters;
        }

        LateMixinDispatcher.FailureMode failureMode() {
            if ("INJECT".equals(operation)) return LateMixinDispatcher.FailureMode.SWALLOW;
            if ("MODIFY_RETURN".equals(operation)) return LateMixinDispatcher.FailureMode.IDENTITY;
            return LateMixinDispatcher.FailureMode.PROPAGATE;
        }

        String signature() {
            return definition.getName() + '>' + target.getName() + '#' + targetMethod.getName()
                + Type.getMethodDescriptor(targetMethod) + '@' + operation
                + (at.isEmpty() ? "" : "(" + at + ")")
                + (selectedOwner.isEmpty() ? "" : '[' + selectedOwner + '.'
                    + selectedName + selectedDescriptor + (selectedStatic ? ":static" : ":instance")
                    + (selectAll ? ":all" : ":" + selectedOrdinal) + ']')
                + ':' + handler.getName()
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
