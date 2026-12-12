# Kinostash TV: shrink, but keep names, so crash reports stay readable.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Media3 finds optional decoders by name; none are bundled, so silence the lookups.
-dontwarn androidx.media3.**

# OkHttp's optional TLS providers.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
