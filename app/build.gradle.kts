plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "pl.jacek.tlumacz"
    compileSdk = 35

    defaultConfig {
        applicationId = "pl.jacek.tlumacz"
        minSdk = 29 // AudioPlaybackCapture wymaga Androida 10+
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // Stały klucz (prywatny projekt hobbystyczny) – dzięki niemu nowe wersje
    // instalują się jako aktualizacja, bez odinstalowywania.
    signingConfigs {
        create("fixed") {
            storeFile = file("signing.keystore")
            storePassword = "tlumacz123"
            keyAlias = "tlumacz"
            keyPassword = "tlumacz123"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("fixed") }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // sherpa-onnx: wrzuć plik sherpa-onnx-*.aar do app/libs (patrz README)
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    // Tłumaczenie i wykrywanie języka na urządzeniu
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")

    // Wbudowany głos offline: Piper (sherpa-onnx) + fonetyzacja espeak-ng
    implementation("com.github.csukuangfj.piper-phonemize:piper-phonemize:v1.6.1")
    implementation("org.apache.commons:commons-compress:1.27.1") // rozpakowanie .tar.bz2 z głosem
}
