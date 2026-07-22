package dev.mcrepl.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Declares the closed release catalog covered by a universal REPL source file. */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
public @interface ReplTarget {
    String versions();
    String[] loaders() default {"*"};
    String[] sides() default {"client", "server"};
    String defaultMapping() default "";
}
