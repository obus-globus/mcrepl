package dev.mcrepl.api;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Java's repeatable-annotation container for {@link SourceMapping}. */
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.TYPE)
public @interface SourceMappings {
    SourceMapping[] value();
}
