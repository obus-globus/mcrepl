package dev.mcrepl.api.mixin;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Selects a supported injection point in an existing target method body. */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface At {
    String value();

    /** Owner of an exact instruction selector; unused by HEAD and TAIL. */
    Class<?> owner() default void.class;

    /** Method or field name of an exact instruction selector. */
    String name() default "";

    /** Zero-based occurrence among exact matches. Mutually exclusive with {@link #all()}. */
    int ordinal() default -1;

    /** Selects every exact match. Mutually exclusive with {@link #ordinal()}. */
    boolean all() default false;
}
