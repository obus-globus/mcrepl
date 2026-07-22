package dev.mcrepl.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Includes a declaration only in matching universal-REPL target compilations. */
@Retention(RetentionPolicy.SOURCE)
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.CONSTRUCTOR,
    ElementType.TYPE, ElementType.ANNOTATION_TYPE})
public @interface Ver {
    String value() default "[,]";
    String versions() default "";
    String[] loaders() default {"*"};
    String[] sides() default {"client", "server"};
}
