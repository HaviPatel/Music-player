import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
}

android {
    namespace = "com.havi.musiclink"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.havi.musiclink"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        // Every GitHub Actions build gets a higher versionCode (its run number), so in-app updates
        // (Settings ▸ App Update) can tell which build is newer. Local builds are 1 / "<base>-dev".
        val ciRun = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull()
        val versionBase = providers.gradleProperty("musiclink.versionBase").get()
        versionCode = ciRun ?: 1
        versionName = if (ciRun != null) "$versionBase.$ciRun" else "$versionBase-dev"
        // 3D covers run a depth model with ONNX Runtime, whose engine is ~36 MB per CPU type: only
        // 64-bit ARM (every phone the app is used on; 32-bit-only and x86 devices can't install it).
        ndk {
            abiFilters += "arm64-v8a"
        }
        // The Library's list (PROTOCOL.md §10): published by GitHub Actions as the release "library".
        buildConfigField(
            "String",
            "LIBRARY_URL",
            "\"https://github.com/havipatel/music-player/releases/download/library/library.json\"",
        )
        // In-app updates: app.json + MusicLink.apk, published by GitHub Actions as the release "app".
        buildConfigField(
            "String",
            "APP_UPDATE_URL",
            "\"https://github.com/havipatel/music-player/releases/download/app/app.json\"",
        )
    }

    signingConfigs {
        // A fixed, committed key (not a secret) so every build — local or CI — can be
        // installed over the previous one without uninstalling first.
        create("shared") {
            storeFile = file("musiclink.keystore")
            storePassword = "android"
            keyAlias = "musiclink"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("shared")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    kotlin {
        compilerOptions {
            jvmTarget = JvmTarget.fromTarget("17")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    // The app's own text is English only; drop the translations that libraries bring along.
    androidResources {
        localeFilters += "en"
    }

    // The APK goes out through GitHub, not the Play Store, so it doesn't need the
    // dependency list Google reads.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // The engine compressed in the APK (13.7 MB instead of 36 MB): a smaller download for every
    // in-app update; Android unpacks it once at install.
    packaging.jniLibs.useLegacyPackaging = true

    packaging.resources {
        excludes += "/META-INF/AL2.0"
        excludes += "/META-INF/LGPL2.1"
        excludes += "/META-INF/*.version"
        excludes += "DebugProbesKt.bin"
    }
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    implementation(libs.kotlinx.coroutines.android)

    // Pixel Watch app link (core/watch, docs/WATCH-APP.md)
    implementation(libs.play.services.wearable)
    implementation(libs.kotlinx.coroutines.play.services)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.palette)
    implementation(libs.onnxruntime.android)

    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.foundation.layout)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.text)
    implementation(libs.androidx.compose.ui.util)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
