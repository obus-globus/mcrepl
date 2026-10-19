package dev.mcrepl.api.mixin;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares a static sidecar handler injected into an existing concrete {@code void} method. An
 * instance target's handler receives the receiver first; a static target's handler does not.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Inject {
    String method();
    At at();

    /**
     * Selects the static target whose first argument is the target class itself when an instance
     * method taking the remaining arguments also exists; that instance method is preferred otherwise.
     */
    boolean staticTarget() default false;
}
