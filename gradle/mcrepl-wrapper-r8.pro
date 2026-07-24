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

# These private methods are resolved by name through MethodHandles. The report-and-return
# variants are selected dynamically from the call-site return type, so R8 cannot discover them.
-keepclassmembers class dev.mcrepl.universal.LateMixinDispatcher {
    private static void noOp();
    private void reportFailure(int,java.lang.Throwable);
    private java.lang.Object reportAndReturnReference(int,java.lang.Throwable,java.lang.Object);
    private boolean reportAndReturnBoolean(int,java.lang.Throwable,boolean);
    private byte reportAndReturnByte(int,java.lang.Throwable,byte);
    private short reportAndReturnShort(int,java.lang.Throwable,short);
    private char reportAndReturnChar(int,java.lang.Throwable,char);
    private int reportAndReturnInt(int,java.lang.Throwable,int);
    private long reportAndReturnLong(int,java.lang.Throwable,long);
    private float reportAndReturnFloat(int,java.lang.Throwable,float);
    private double reportAndReturnDouble(int,java.lang.Throwable,double);
}
