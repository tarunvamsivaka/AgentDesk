import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    id("org.cyclonedx.bom")
}

group = "com.agentdesk"
version = "3.0.0-rc2"

tasks.withType<org.cyclonedx.gradle.CycloneDxTask>().configureEach {
    includeConfigs.set(listOf("releaseRuntimeClasspath"))
    destination.set(rootProject.file("build/reports"))
}

android {
    namespace = "com.agentdesk.app"
    // Architecture decision: compileSdk is intentionally set to 36 (one ahead of targetSdk = 35)
    // to allow compilation against Android 16 preview / early-access APIs while targetSdk = 35
    // strictly preserves Android 15 runtime behavior, permissions, and sandbox guarantees.
    compileSdk = 36

    defaultConfig {
        applicationId = "com.agentdesk.app"
        minSdk = 29
        targetSdk = 35
        val appVersionCode = (project.findProperty("versionCode") as? String)?.toIntOrNull()
            ?: System.getenv("VERSION_CODE")?.toIntOrNull()
            ?: 18
        val appVersionName = (project.findProperty("versionName") as? String)
            ?: System.getenv("VERSION_NAME")
            ?: "3.0.0"

        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("AGENTDESK_KEYSTORE_PATH") ?: System.getenv("KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("AGENTDESK_KEYSTORE_PASSWORD") ?: System.getenv("KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("AGENTDESK_KEY_ALIAS") ?: System.getenv("KEY_ALIAS") ?: ""
                keyPassword = System.getenv("AGENTDESK_KEY_PASSWORD") ?: System.getenv("KEY_PASSWORD") ?: ""
            }
        }
    }

    buildTypes {
        debug {
            isDebuggable = true
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfigs.findByName("release")?.takeIf { it.storeFile?.exists() == true }?.let {
                signingConfig = it
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "**/DebugProbesKt.bin",
                "**/*.version",
                "META-INF/*.version",
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/license.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/notice.txt",
                "META-INF/*.kotlin_module"
            )
        }
        jniLibs {
            useLegacyPackaging = false
        }
    }

    if (project.findProperty("enableAbiSplits")?.toString()?.toBoolean() == true) {
        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a", "armeabi-v7a", "x86_64")
                isUniversalApk = false
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Core
    implementation(project(":core:common"))
    implementation(project(":core:persistence"))
    implementation(project(":core:settings"))
    implementation(project(":core:device"))
    implementation(project(":core:security"))

    // Agent + Tools + Knowledge
    implementation(project(":agent"))
    implementation(project(":tools"))
    implementation(project(":knowledge"))

    // Features (Agentic Core + RAG + Security)
    implementation(project(":feature:chat"))
    implementation(project(":feature:library"))
    implementation(project(":feature:settings"))

    // AndroidX
    implementation(libs.android.core.ktx)
    implementation(libs.android.lifecycle.runtime)
    implementation(libs.android.lifecycle.runtime.compose)
    implementation(libs.android.activity.compose)

    // Compose
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.extended)
    implementation(libs.compose.material3.adaptive.suite)
    implementation(libs.compose.adaptive)
    implementation(libs.compose.adaptive.layout)
    implementation(libs.compose.adaptive.navigation)

    // Navigation
    implementation(libs.navigation.compose)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    // WorkManager + Hilt integration
    implementation(libs.workmanager)
    implementation(libs.hilt.work)
    ksp(libs.hilt.work.compiler)

    // Debug
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    // Tests
    testImplementation(libs.junit)
    testImplementation(libs.datastore.preferences)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.android.test.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
}
