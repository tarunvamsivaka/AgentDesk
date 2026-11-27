# Consumer ProGuard rules for core:persistence

# SQLCipher JNI native bindings and SQLiteOpenHelper reflection
-keep class net.zetetic.** { *; }
-dontwarn net.zetetic.**
-keepclasseswithmembernames class * {
    native <methods>;
}

# Room Database, DAOs, and Entities
-keep class com.agentdesk.core.persistence.entity.** { *; }
-keep class com.agentdesk.core.persistence.dao.** { *; }
-keep class com.agentdesk.core.persistence.db.** { *; }
-keep class * extends androidx.room.RoomDatabase
-keepclassmembers class * {
    @androidx.room.* <methods>;
}
-dontwarn androidx.room.paging.**
