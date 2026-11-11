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
        versionCode = 29
        versionName = "0.29.0"
    }

    buildFeatures {
        aidl = true // the projection helper interface
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
// Only dependency: Shizuku (Apache-2.0), which starts the projection helper with shell rights.

// APK file name carries the version: BikeScreen-v0.2.0-debug.apk / -release.apk
base { archivesName.set("BikeScreen-v${android.defaultConfig.versionName}") }

dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
}
