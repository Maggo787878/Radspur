plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("app.cash.paparazzi")
}

// Release signing comes from environment variables (set as GitHub secrets in CI).
// Without them the release build is signed with the debug key.
val ksFile = System.getenv("RADSPUR_KEYSTORE")
// Leerzeichen/Zeilenumbrüche, die beim Einfügen der Secrets mitkommen, ignorieren.
fun secret(name: String) = System.getenv(name)?.trim()

android {
    namespace = "app.radspur"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.radspur"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("RADSPUR_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("RADSPUR_VERSION_NAME") ?: "0.1.0"
    }

    signingConfigs {
        if (ksFile != null) {
            create("release") {
                storeFile = file(ksFile)
                storePassword = secret("RADSPUR_KEYSTORE_PASSWORD")
                keyAlias = secret("RADSPUR_KEY_ALIAS")
                keyPassword = secret("RADSPUR_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (ksFile != null) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.core:core-ktx:1.15.0")

    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation("org.osmdroid:osmdroid-android:6.1.20")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // echte org.json statt Android-Platzhalter (Server-Test)
}
