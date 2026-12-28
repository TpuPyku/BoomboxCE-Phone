// The Android app: the server (:server) in a foreground service, the Google login in a WebView (the cookies stay on
// the phone, sealed with the Android keystore). No AndroidX: the platform's own Activity, WebView, Notification.
import java.util.Properties

plugins {
    id("com.android.application")
}

// The release key: outside any repo (%USERPROFILE%\.vesta\boombox-phone.properties: storeFile, storePassword,
// keyAlias, keyPassword). Missing: the release build is left unsigned.
val keyProps = File(System.getProperty("user.home"), ".vesta/boombox-phone.properties").takeIf { it.isFile }
    ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

android {
    namespace = "boombox.phone.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.tpupyku.boomboxce.phone"
        minSdk = 26
        targetSdk = 36
        versionCode = 12
        versionName = "0.6.6"
    }

    signingConfigs {
        if (keyProps != null) create("release") {
            storeFile = File(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false   // (ktor and kotlinx.serialization without keep rules: plain is safer)
            if (keyProps != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf("META-INF/INDEX.LIST", "META-INF/DEPENDENCIES", "META-INF/*.kotlin_module",
            "META-INF/versions/9/previous-compilation-data.bin")
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":server"))
}
