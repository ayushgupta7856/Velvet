# JNI bridge: native code calls these by name.
-keep class com.velvet.app.core.llm.LlamaNative { *; }
-keep interface com.velvet.app.core.llm.TokenCallback { *; }
-keep class * implements com.velvet.app.core.llm.TokenCallback { *; }

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class ** {
    kotlinx.serialization.KSerializer serializer(...);
}

# SQLCipher
-keep class net.zetetic.database.** { *; }
-dontwarn net.zetetic.database.**

# sherpa-onnx: JNI reads config classes and fields by name
-keep class com.k2fsa.sherpa.onnx.** { *; }

# commons-compress optional codecs
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**
