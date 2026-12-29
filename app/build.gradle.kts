plugins { id("com.android.application") version "9.2.1" }

android {
    namespace = "app.fold.voice"
    compileSdk = 37
    buildFeatures { buildConfig = true }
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
    buildTypes.create("rustore") {
        initWith(buildTypes.getByName("release"))
        matchingFallbacks += "release"
    }
    // Keep the website installer and its network client out of the store APK.
    for (variant in listOf("debug", "personal", "release")) {
        sourceSets.getByName(variant).apply {
            kotlin.srcDir("src/direct/kotlin")
            if (variant != "debug") manifest.srcFile("src/direct/AndroidManifest.xml")
        }
    }
    // Explicit local experiment. Never put streaming weights in release, personal or RuStore.
    if (providers.gradleProperty("bundleStream").isPresent) {
        buildTypes.create("stream") {
            initWith(buildTypes.getByName("release"))
            matchingFallbacks += "release"
            versionNameSuffix = "-stream"
        }
        sourceSets.getByName("stream").apply {
            kotlin.srcDir("src/direct/kotlin")
            manifest.srcFile("src/direct/AndroidManifest.xml")
        }
        val verifyStream = tasks.register<Exec>("verifyStreamAssets") {
            commandLine("bash", rootProject.file("scripts/models.sh"), "--check-stream")
        }
        for (variant in listOf("debug", "stream")) {
            buildTypes.getByName(variant).buildConfigField("boolean", "BUNDLED_STREAM", "true")
            sourceSets.getByName(variant).assets.srcDir(rootProject.file("build/ladvo/stream/bundled"))
            tasks.matching { it.name == "merge${variant.replaceFirstChar { c -> c.uppercase() }}Assets" }
                .configureEach { dependsOn(verifyStream) }
        }
    }
    defaultConfig {
        applicationId = "app.fold.voice"
        buildConfigField("boolean", "BUNDLED_STREAM", "false")
        minSdk = 34
        targetSdk = 37
        versionCode = 21
        versionName = "0.8.0"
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
