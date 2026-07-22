package dev.mcrepl.api.mixin;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Selects a supported injection point in an existing target method body. */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface At {
    String value();
}
