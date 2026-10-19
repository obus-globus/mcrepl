-dontoptimize
-dontobfuscate
-dontwarn **

-keepattributes Exceptions,InnerClasses,Signature,Deprecated,*Annotation*,EnclosingMethod,MethodParameters

-keep class dev.mcrepl.universal.Main {
    public static void main(java.lang.String[]);
}

-keep class dev.mcrepl.universal.agent.AgentLauncher {
    public static void premain(java.lang.String,java.lang.instrument.Instrumentation);
    public static void agentmain(java.lang.String,java.lang.instrument.Instrumentation);
}

# Invoked reflectively by AgentLauncher from an isolated payload loader.
-keep class dev.mcrepl.universal.Bootstrap {
    public static void premain(java.lang.String,java.lang.instrument.Instrumentation);
    public static void agentmain(java.lang.String,java.lang.instrument.Instrumentation);
}

-keep class dev.mcrepl.universal.loader.** { *; }
-keep class dev.mcrepl.universal.mixin.** { *; }
-keep class dev.mcrepl.api.** { *; }
# Its constant is inlined everywhere, but keeping it preserves the "R8 removes only library
# classes" invariant that verifyUniversalJar checks.
-keep class dev.mcrepl.universal.BuildVersion { *; }

-keepclassmembers class dev.mcrepl.universal.** {
    public *;
    protected *;
}

# This is a deliberately small dynamic-linker ABI. Several private methods are resolved by
# MethodHandles names selected from runtime call-site types, which static shrinking cannot see.
-keep class dev.mcrepl.universal.LateMixinDispatcher { *; }
