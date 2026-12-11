# Instrumentation exercises constructors/helpers that the debug application's R8 cannot see.
-keep class io.github.shaonialife.carptocar.aap.AaCodecPipeline** { *; }
-keep class io.github.shaonialife.carptocar.aap.AaAnnexB** { *; }
-keep class io.github.shaonialife.carptocar.aap.AaVideoGate** { *; }
-keep class io.github.shaonialife.carptocar.aap.AaDecodeProbe** { *; }
-keep class kotlin.** { *; }
