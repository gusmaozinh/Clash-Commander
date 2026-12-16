plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.arenaai.clash"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.arenaai.clash"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        // The target Xiaomi/modern Android phones use 64-bit ARM. Excluding
        // desktop x86 and legacy 32-bit native runtimes keeps the APK smaller.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }
    // Reuse the existing offline card classifier and its labels from the repository app.
    sourceSets.getByName("main").assets.srcDir(rootProject.file("../app/src/main/assets"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    // Bundled on-device OCR; no cloud key or network request is required.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("org.pytorch:pytorch_android_lite:2.1.0")
    // ONNX Runtime for offline object detection on Android.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    testImplementation("junit:junit:4.13.2")
}
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
