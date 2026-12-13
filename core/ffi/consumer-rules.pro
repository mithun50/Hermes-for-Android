# JNA + UniFFI: generated bindings are looked up reflectively.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-keep class io.github.mithun50.hermes.ffi.** { *; }
-dontwarn java.awt.**
