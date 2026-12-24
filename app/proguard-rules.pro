# Shrink and optimise, but keep names, so crash reports stay readable. (The TV app's rules are the same.)
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# The streaming server's process is found by its number (Process.pid).
-keepclassmembers class java.lang.ProcessImpl { int pid; }

# Media3 finds optional decoders by name; none are bundled, so silence the lookups.
-dontwarn androidx.media3.**

# OkHttp's optional TLS providers.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
