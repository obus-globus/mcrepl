package dev.mcrepl.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the execution lane a REPL entry class needs: {@code async}, {@code client-main}, or
 * {@code server-main}. The CLI and graphical injector read it from the compiled entry class and
 * use it whenever no explicit {@code --mode} is given.
 */
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.TYPE)
public @interface ReplMode {
    String value();
}
