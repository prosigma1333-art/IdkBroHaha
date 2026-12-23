plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The voice library is not on Maven Central, so fetch it from its GitHub release on first build.
val sherpa = file("libs/sherpa-onnx-1.13.8.aar")
if (!sherpa.exists()) {
    sherpa.parentFile.mkdirs()
    val part = file("libs/sherpa.part")
    uri("https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.8/sherpa-onnx-1.13.8.aar")
        .toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
    check(part.renameTo(sherpa)) { "Could not save the sherpa-onnx library" }
}

android {
    namespace = "com.storymaker"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.storymaker"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    // Fixed debug key, so a newer build installs over the old one and keeps the voice model.
    signingConfigs.getByName("debug") {
        storeFile = rootProject.file("debug.keystore")
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(files(sherpa))
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.media3:media3-transformer:1.11.2")
    implementation("androidx.media3:media3-effect:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    implementation("androidx.media3:media3-common:1.11.2")
    implementation("org.apache.commons:commons-compress:1.27.1")
}
