# ClipForge release rules (P4). Keep conservative; R8 full mode handles the rest.

# kotlinx-serialization: keep generated serializers.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class ** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class app.clipforge.**$$serializer { *; }
-keepclassmembers class app.clipforge.** { *** Companion; }
-keepclasseswithmembers class app.clipforge.** { kotlinx.serialization.KSerializer serializer(...); }

# Enum constants are persisted BY NAME (AppSettings.ThemeMode / PreviewQuality / PerformanceMode,
# MediaKind, BlendMode, FadeShape, every LenientEnumSerializer) and read back with valueOf();
# a renamed constant would read as unknown. Explicit, so this does not depend on R8's default.
-keepclassmembers enum app.clipforge.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
    <fields>;
}

# Room entities/DAOs are reflected at runtime.
-keep class app.clipforge.data.db.** { *; }

# Media3 keeps its own consumer rules; belt-and-braces for Transformer callbacks.
-keep class androidx.media3.transformer.** { *; }

# Room: generated *_Impl classes are instantiated by reflection.
-keep class * extends androidx.room.RoomDatabase { *; }
