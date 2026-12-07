# Hilt/Room/Media3 ship consumer rules.
# LiteRT's Kotlin API is reached from its native code (JNI), which R8 can't see; its AAR has rules for the old TFLite classes only.
-keep class com.google.ai.edge.litert.** { *; }
