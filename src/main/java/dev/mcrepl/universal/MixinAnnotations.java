package dev.mcrepl.universal;

/** Descriptors of the mcREPL Mixin annotations as they appear in submitted class files. */
final class MixinAnnotations {
    static final String MIXIN = "Ldev/mcrepl/api/mixin/Mixin;";
    static final String AT = "Ldev/mcrepl/api/mixin/At;";

    private MixinAnnotations() {}

    /** Operation declared by a handler annotation, or null for any other annotation. */
    static String operation(String descriptor) {
        if ("Ldev/mcrepl/api/mixin/Inject;".equals(descriptor)) return "INJECT";
        if ("Ldev/mcrepl/api/mixin/Replace;".equals(descriptor)) return "REPLACE";
        if ("Ldev/mcrepl/api/mixin/ModifyReturn;".equals(descriptor)) return "MODIFY_RETURN";
        if ("Ldev/mcrepl/api/mixin/Redirect;".equals(descriptor)) return "REDIRECT";
        return null;
    }
}
