package dev.mcrepl.api.mixin;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Replaces exact selected invocation or field operations with a static typed handler. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Redirect {
    /** Name of the enclosing target method. */
    String method();

    /** Source-namespace JVM descriptor of the enclosing target method. */
    String descriptor();

    /** Exact operation and explicit occurrence selection. */
    At at();

    /** Disambiguates a static operation whose first argument is its declared owner type. */
    boolean staticTarget() default false;
}
