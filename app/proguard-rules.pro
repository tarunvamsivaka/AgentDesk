# ============================================================
# AgentDesk ProGuard Rules
# ============================================================

# --- SQLCipher ---
# SQLCipher uses JNI native bindings and SQLiteOpenHelper reflection
-keep class net.zetetic.** { *; }
-dontwarn net.zetetic.**
-keepclasseswithmembernames class * {
    native <methods>;
}

# --- Room ---
-keep class com.agentdesk.core.persistence.entity.** { *; }
-keep class com.agentdesk.core.persistence.dao.** { *; }
-keep class com.agentdesk.core.persistence.db.** { *; }
-keep class * extends androidx.room.RoomDatabase
-keepclassmembers class * {
    @androidx.room.* <methods>;
}
-dontwarn androidx.room.paging.**

# --- Hilt / Dagger ---
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep @dagger.hilt.android.HiltAndroidApp class * { *; }
-keep @dagger.hilt.android.lifecycle.HiltViewModel class * { *; }
-keep @dagger.hilt.InstallIn class * { *; }
-keepclassmembers class * {
    @javax.inject.Inject <init>(...);
    @javax.inject.Inject <fields>;
}

# --- WorkManager ---
-keep class * extends androidx.work.Worker { *; }
-keep class * extends androidx.work.ListenableWorker { *; }
-keep class * extends androidx.work.CoroutineWorker { *; }
-keepclassmembers class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# --- Kotlinx Serialization ---
-keepattributes *Annotation*, InnerClasses, EnclosingMethod, Signature
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class **.*$serializer {
    static **.$serializer INSTANCE;
}
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}

# --- Coroutines ---
-keepclassmembers class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**

# --- Kotlin ---
-keep class kotlin.Metadata { *; }
-keepclassmembers class ** {
    @kotlin.jvm.JvmStatic <methods>;
    @kotlin.jvm.JvmField <fields>;
}

# --- AgentDesk Agent/Policy Engine ---
# Invariant: PolicyEngine and Intent rules must never be obfuscated or stripped
-keep class com.agentdesk.agent.policy.PolicyEngine { *; }
-keepclassmembers class com.agentdesk.agent.policy.PolicyEngine {
    public static ** FORBIDDEN_INTENTS;
}
-keep class com.agentdesk.agent.rule.Intents { *; }

# --- AgentDesk v3.0 Action Agent, Accessibility & RAM Tier Contracts ---
-keep class com.agentdesk.app.service.AgentDeskAccessibilityService { *; }
-keep class com.agentdesk.app.service.AgentDeskAccessibilityService$AccessibilityEntryPoint { *; }
-keep class com.agentdesk.app.service.ActionOverlayController { *; }
-keep class com.agentdesk.app.service.AccessibilityUiAutomationActuator { *; }
-keepnames class com.agentdesk.core.common.agent.**
-keepnames class com.agentdesk.core.common.model.RamCapabilityTier
-keepnames class com.agentdesk.core.common.model.RamCapabilityProfile

# --- Compose ---
-keep class androidx.compose.ui.tooling.preview.** { *; }
-dontwarn androidx.compose.**

# --- DataStore ---
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { *; }


# Strip sensitive diagnostic logging and stack traces in release artifacts
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
-assumenosideeffects class java.lang.Throwable {
    public void printStackTrace();
}
