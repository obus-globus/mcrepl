package net.minecraftforge.fml.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Compile-only union of the 1.8-1.12 and modern annotation members.
 * Target loaders supply the actual annotation type.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Mod {
    String modid() default "";
    String value() default "";
    String name() default "";
    String version() default "";
}

