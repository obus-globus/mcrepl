-dontoptimize
-dontobfuscate
-dontwarn **

-keepattributes Exceptions,InnerClasses,Signature,Deprecated,*Annotation*,EnclosingMethod,MethodParameters

-keep class dev.mcrepl.universal.Main {
    public static void main(java.lang.String[]);
}

-keep class dev.mcrepl.universal.Bootstrap {
    public static void premain(java.lang.String,java.lang.instrument.Instrumentation);
    public static void agentmain(java.lang.String,java.lang.instrument.Instrumentation);
}

-keep class dev.mcrepl.universal.loader.** { *; }
-keep class dev.mcrepl.universal.mixin.** { *; }
-keep class dev.mcrepl.api.** { *; }

-keepclassmembers class dev.mcrepl.universal.** {
    public *;
    protected *;
}

# These two private methods are copied/invoked by name by the late-Mixin backend.
-keepclassmembers class dev.mcrepl.universal.LateMixinDispatcher {
    private static void noOp();
    private void reportFailure(int,java.lang.Throwable);
}
