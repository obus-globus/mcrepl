package dev.mcrepl.api.mixin;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Replaces an exact target method body with a static, exact-typed handler. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Replace {
    String method();

    /**
     * Selects the static target whose first argument is the target class itself when an instance
     * method taking the remaining arguments also exists; that instance method is preferred otherwise.
     */
    boolean staticTarget() default false;
}
