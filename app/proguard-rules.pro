# Keep defaults.

# The Rust sync engine: JNA finds UniFFI's structures and callbacks by reflection.
-keep class com.sun.jna.** { *; }
-keep class * extends com.sun.jna.** { *; }
-keep class uniffi.vault_stickies_ffi.** { *; }
-dontwarn java.awt.**
