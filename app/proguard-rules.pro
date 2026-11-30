# NeoDM release R8 rules (spec 012, US-8.10, T024).
# R8 full mode (AGP 9 default) + resource shrinking. These rules keep
# the app working after minification. The libraries below also ship
# their own consumer rules; this is the explicit, audited set — if a
# rule is removed, the release build must be re-verified end-to-end
# (downloads, resume, publish) on the reference device (SC-8.10).

# --- Attributes R8 needs for annotations + signatures ---
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes Exceptions
-keepattributes InnerClasses
-keepattributes EnclosingMethod

# --- Hilt / Dagger ---
# The Application (manifest entry point) + Hilt's generated
# components. Hilt's own consumer rules keep the generated modules;
# these cover the app's entry points.
-keep class com.dreamsofts.neodm.NeoDMApplication { *; }
-keep class * extends dagger.hilt.android.HiltAndroidApp { *; }

# --- Room ---
# Entities, DAOs, database + migrations (Room generates *_Impl; the
# entity/DAO signatures must survive). The data package is the app's
# own code, not a library — keeping it costs nothing measurable.
-keep class com.dreamsofts.neodm.data.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# --- kotlinx.serialization ---
# @Serializable classes: keep the generated $serializer + Companion.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keep class **$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    *** serializer(...);
}
-keep class kotlinx.serialization.** { *; }

# --- OkHttp / Okio ---
# Platform detection uses Class.forName; keep the public API +
# platform classes.
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**

# --- WorkManager ---
# Workers are instantiated by reflection (WorkerFactory).
-keep class * extends androidx.work.ListenableWorker { *; }
-keep class androidx.work.** { *; }

# --- Ktor + Netty (MCP LAN server, :mcp) ---
# The Netty engine is selected explicitly in code
# (embeddedServer(Netty, ...) in LanTransport.kt), but the NIO
# transport + Ktor engine classes must not be stripped.
-keep class io.ktor.server.netty.** { *; }
-keep class io.ktor.server.engine.** { *; }
-keep class io.netty.channel.socket.nio.** { *; }
-keep class io.netty.channel.nio.** { *; }
-keep class io.netty.util.internal.** { *; }
-keep class io.netty.bootstrap.** { *; }
# Netty's OPTIONAL dependencies (never on the Android classpath):
# tcnative SSL, Log4J/Log4J2 logging, OSGi, BlockHound, GraalVM,
# JFR, JMX, LDAP — Netty guards each with an availability check, so
# none is needed at runtime. Without these, R8 full mode fails the
# release build on "Missing class" (2026-11-30).
-dontwarn io.netty.internal.tcnative.**
-dontwarn org.apache.log4j.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.osgi.**
-dontwarn reactor.blockhound.**
-dontwarn com.oracle.svm.**
-dontwarn java.lang.management.**
-dontwarn javax.naming.**
-dontwarn jdk.jfr.**

# --- MCP SDK ---
# The SDK uses kotlinx.serialization for JSON-RPC (covered above);
# keep its public server API.
-keep class io.modelcontextprotocol.kotlin.sdk.** { *; }

# --- App: BuildConfig + navigation args ---
-keep class com.dreamsofts.neodm.BuildConfig { *; }
# Parcelable / Serializable (navigation args, Room entities).
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}
