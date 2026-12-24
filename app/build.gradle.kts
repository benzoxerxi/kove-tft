import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Optional remote diagnostics sink. Leave unset for a standalone public build.
val ingestUrl = System.getenv("KOVE_INGEST_URL") ?: ""
val ingestKey = System.getenv("KOVE_INGEST_KEY") ?: ""
val keystorePath = System.getenv("KOVE_KEYSTORE") ?: ""

fun q(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.benzos.kovetft"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.benzos.kovetft"
        minSdk = 26
        targetSdk = 35
        versionCode = 32
        versionName = "0.9.1"
        buildConfigField("String", "KOVE_INGEST_URL", q(""))
        buildConfigField("String", "KOVE_INGEST_KEY", q(""))
    }

    signingConfigs {
        if (keystorePath.isNotBlank()) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KOVE_KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("KOVE_KEY_ALIAS") ?: "kove-tft"
                keyPassword = System.getenv("KOVE_KEY_PASSWORD")
                    ?: System.getenv("KOVE_KEYSTORE_PASSWORD") ?: ""
            }
        }
    }

    buildTypes {
        debug {
            // Debug builds never carry the remote ingest credentials.
            buildConfigField("String", "KOVE_INGEST_URL", q(""))
            buildConfigField("String", "KOVE_INGEST_KEY", q(""))
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
            buildConfigField("String", "KOVE_INGEST_URL", q(ingestUrl))
            buildConfigField("String", "KOVE_INGEST_KEY", q(ingestKey))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core"))

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("com.google.zxing:core:3.5.3")
}
