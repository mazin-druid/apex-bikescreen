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
        versionCode = 50
        versionName = "0.49.0"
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
    // in-app adb: pair with this phone's own wireless debugging and start the helper (no Shizuku app)
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("com.github.MuntashirAkon:sun-security-android:1.1") // self-signed cert for adb TLS
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1") // pairing needs the platform Conscrypt
    implementation("com.google.zxing:core:3.5.3") // bike draws its pairing QR
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0") // main scans it, no camera permission
    testImplementation("junit:junit:4.13.2")
}
