plugins { id("com.android.application") version "9.2.1" }

android {
    namespace = "app.fold.voice"
    compileSdk = 37
    androidResources {
        noCompress += "onnx"
        // Also keep a developer's older, fully populated assets directory out of the APK.
        ignoreAssetsPatterns.addAll(listOf("model.int8.onnx", "editor.gguf", "*.part"))
    }
    // Keep update compatibility with the existing local APK. No debug probes in the personal build.
    buildTypes.create("personal") {
        initWith(buildTypes.getByName("release"))
        signingConfig = signingConfigs.getByName("debug")
        isDebuggable = false
    }
    defaultConfig {
        applicationId = "app.fold.voice"
        minSdk = 34
        targetSdk = 37
        versionCode = 18
        versionName = "0.7.4"
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "app.fold.voice.LayoutProbe"
    }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.26.0")
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("androidx.window:window:1.5.1")
    implementation("com.google.mlkit:genai-speech-recognition:1.0.0-beta1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
