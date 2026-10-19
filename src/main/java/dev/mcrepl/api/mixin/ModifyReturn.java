package dev.mcrepl.api.mixin;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Passes every normal return value of an exact target method through a handler. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ModifyReturn {
    String method();

    /**
     * Selects the static target whose first argument is the target class itself when an instance
     * method taking the remaining arguments also exists; that instance method is preferred otherwise.
     */
    boolean staticTarget() default false;
}
