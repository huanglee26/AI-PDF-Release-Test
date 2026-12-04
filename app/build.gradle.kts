import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.makitian.aipdf"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.makitian.aipdf"
        minSdk = 26
        targetSdk = 35
        versionCode = 24
        versionName = "0.4.2"
        // phones today are 64-bit ARM: shipping only that halves the download
        ndk { abiFilters += "arm64-v8a" }
    }
    // the build machine's installed NDK / CMake (set by the GitHub workflow)
    providers.gradleProperty("ndkVer").orNull?.takeIf { it.isNotBlank() }?.let { ndkVersion = it }
    // PDFium bridge (app/src/main/cpp): text in column order, bookmarks, fast page copying
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            providers.gradleProperty("cmakeVer").orNull?.takeIf { it.isNotBlank() }?.let { version = it }
        }
    }
    // Fixed key so new builds install over old ones without losing the index
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore"); storePassword = "android"
            keyAlias = "androiddebugkey"; keyPassword = "android"
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        jniLibs { pickFirsts += "**/libpdfium.so" }
    }
    androidResources { noCompress += "tflite" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.06.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.google.mediapipe:tasks-text:0.10.35")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
