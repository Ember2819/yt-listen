# R8 rules for Listen (release). Library AARs ship their own consumer rules for AndroidX, Media3, Room,
# WorkManager, Coil, OkHttp and kotlinx-coroutines; this file covers what they don't and anything we
# (or our libraries) touch reflectively.

# Keep readable stack traces in crash reports without keeping names.
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*
-renamesourcefileattribute SourceFile

# ---------------------------------------------------------------------------------------------
# NewPipeExtractor. Services, link handlers and time-ago patterns are looked up by name
# (Class.forName on "...timeago.patterns.<lang>"), and the YouTube player JS is run in Rhino, which
# generates/loads classes at runtime. Keep the whole extractor rather than chase each reflective use;
# it's pure Java and R8 still strips the code we never reach in other libraries.
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-dontwarn org.schabi.newpipe.extractor.**

# nanojson (JSON parser used by the extractor): builders use reflection-free code, but keep it intact
# because the extractor relies on its exact exception types/messages for flow control.
-keep class com.grack.nanojson.** { *; }

# Mozilla Rhino (+ rhino-engine JSR-223 bridge). Rhino resolves its own classes by name
# (e.g. org.mozilla.javascript.optimizer.Codegen, NativeXxx init via reflection) and implements
# java.beans / javax.script / jdk.dynalink APIs that don't exist on Android.
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn java.beans.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-dontwarn javax.lang.model.**

# jsoup: optional re2j regex engine is looked up reflectively.
-dontwarn com.google.re2j.**

# Protobuf lite (YouTube innertube messages in the extractor): fields are read reflectively.
-keep class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
-dontwarn com.google.protobuf.**

# Annotations-only dependencies.
-dontwarn javax.annotation.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.jetbrains.annotations.**

# ---------------------------------------------------------------------------------------------
# youtubedl-android: Jackson maps yt-dlp's JSON onto its model classes (VideoInfo, VideoFormat, ...)
# via reflection; the library also extracts Python by resource/asset names. Keep the package whole.
-keep class com.yausername.** { *; }
-dontwarn com.yausername.**

# Jackson databind (pulled in by youtubedl-android).
-keep class com.fasterxml.jackson.annotation.** { *; }
-keep class com.fasterxml.jackson.databind.ext.** { *; }
-keepclassmembers class * {
    @com.fasterxml.jackson.annotation.JsonCreator *;
    @com.fasterxml.jackson.annotation.JsonProperty *;
}
-keepnames class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.databind.**
-dontwarn java.beans.**
-dontwarn org.w3c.dom.bootstrap.DOMImplementationRegistry

# commons-compress / commons-io (Python archive extraction in youtubedl-android).
# ExtraFieldUtils registers ZipExtraField implementations by Class.newInstance(); without this R8 merges or
# abstracts them and YoutubeDL.init() dies with "class X is not a concrete class" (seen on the probe build).
-keep class org.apache.commons.compress.archivers.zip.** { *; }
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn org.brotli.dec.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.objectweb.asm.**

# ---------------------------------------------------------------------------------------------
# kotlinx.serialization: keep generated serializers and companion lookups for our @Serializable
# classes (download part metadata, type-safe navigation routes).
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class dev.ytlisten.** { *; }
-keepclassmembers class dev.ytlisten.** {
    *** Companion;
}
-dontnote kotlinx.serialization.**

# ---------------------------------------------------------------------------------------------
# Our own components. Manifest-declared classes (activity, services, receivers, provider) are kept
# by AAPT-generated rules; WorkManager instantiates workers by class name from its database, so keep
# their names and constructors even if a future refactor drops the manifest/direct references.
-keep class * extends androidx.work.ListenableWorker {
    <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class dev.ytlisten.** extends android.content.BroadcastReceiver { <init>(); }

# Room entities are mapped by generated code (no reflection), but keep the database class name stable
# because Room finds AppDatabase_Impl by name.
-keep class * extends androidx.room.RoomDatabase { <init>(); }

# OkHttp / Okio optional platform integrations.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
