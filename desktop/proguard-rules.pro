# Shrink only: drop unused classes (e.g. the ~2,000 unused Material icons). No renaming or optimising.
-dontobfuscate
-dontoptimize

# Kinostash itself (shared code and desktop app), including things reached by reflection.
-keep class app.kinostash.** { *; }

# Video engine bindings: JNA and vlcj call into native code by reflection.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uk.co.caprica.vlcj.** { *; }
-dontwarn uk.co.caprica.vlcj.**
-dontwarn com.sun.jna.**

# Networking, JSON, images, coroutines (service loaders / reflection).
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keep class org.json.** { *; }
-keep class coil3.** { *; }
-dontwarn coil3.**
-keep class kotlinx.coroutines.swing.** { *; }
-keep class kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keepnames class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
-dontnote **
-dontwarn kotlinx.datetime.**
-dontwarn kotlinx.serialization.**
