# Shizuku and the root shell start classes of this app by name, and the crash reports people send
# are read without a mapping file. Only the libraries are worth shrinking.
-dontobfuscate
-keep class moe.dov.telesim.** { *; }
-keep class com.google.android.mms.** { *; }
-keepattributes SourceFile,LineNumberTable
