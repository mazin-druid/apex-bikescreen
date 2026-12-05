import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.bikescreen"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.bikescreen"
        minSdk = 29 // Android 10+ (bike screen); main phone needs 12+, checked in the app
        targetSdk = 36
        versionCode = 61
        versionName = "0.59.0"
    }

    // Release signing key lives OUTSIDE the repo (never commit it): ~/.android-keys/apex/keystore.properties
    // holds storeFile, storePassword, keyAlias, keyPassword. Without it, release builds come out unsigned.
    val keyProps = File(System.getProperty("user.home"), ".android-keys/apex/keystore.properties")
        .takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    signingConfigs {
        if (keyProps != null) create("release") {
            storeFile = file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            // no shrinking: the screen helper is launched from this APK by class name (app_process)
            isMinifyEnabled = false
            if (keyProps != null) signingConfig = signingConfigs.getByName("release")
        }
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
// APK file name carries the version: Apex-v0.50.0-debug.apk / -release.apk
base { archivesName.set("Apex-v${android.defaultConfig.versionName}") }

dependencies {
    // in-app adb: pair with this phone's own wireless debugging and start the helper (no Shizuku app)
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("com.github.MuntashirAkon:sun-security-android:1.1") // self-signed cert for adb TLS
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1") // pairing needs the platform Conscrypt
    implementation("com.google.zxing:core:3.5.3") // bike draws its pairing QR
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0") // main scans it, no camera permission
    testImplementation("junit:junit:4.13.2")
}
