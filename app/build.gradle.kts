plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.makitian.aipdf"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.makitian.aipdf"
        minSdk = 26
        targetSdk = 35
        versionCode = 46
        versionName = "1.11.1"
        // phones today are 64-bit ARM: shipping only that halves the download
        ndk { abiFilters += "arm64-v8a" }
        // checks that run on an Android phone (an emulator in the GitHub workflow): Android's own regex engine and classes
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
    // unit tests can draw screens (Robolectric): the self-check pictures of Word and EPUB pages
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.systemProperty("roborazzi.test.record", "true"); it.testLogging { showStandardStreams = true } }
        }
    }
}

dependencies {
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.81.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.81.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.google.mediapipe:tasks-text:0.10.35")
    // sharper source picking: a small model that scores question + passage pairs
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")
    implementation("com.google.mlkit:text-recognition:16.0.1")
}

