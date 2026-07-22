package dev.mcrepl.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Selects the author-facing Minecraft names used by matching target compilations. */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
@Repeatable(SourceMappings.class)
public @interface SourceMapping {
    String value();
    String versions() default "[,]";
    String[] loaders() default {"*"};
    String[] sides() default {"client", "server"};
}
