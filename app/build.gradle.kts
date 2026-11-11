plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.bikescreen"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.bikescreen"
        minSdk = 31 // Android 12+
        targetSdk = 36
        versionCode = 5
        versionName = "0.5.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
// No dependencies on purpose: everything uses built-in Android APIs.

// APK file name carries the version: BikeScreen-v0.2.0-debug.apk / -release.apk
base { archivesName.set("BikeScreen-v${android.defaultConfig.versionName}") }

dependencies {
    testImplementation("junit:junit:4.13.2")
}
