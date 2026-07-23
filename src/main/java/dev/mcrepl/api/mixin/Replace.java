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

    /** Disambiguates the rare static target whose first argument is the target class itself. */
    boolean staticTarget() default false;
}
