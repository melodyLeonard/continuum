plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "app.continuum.tv"
    compileSdk = 34
    defaultConfig {
        applicationId = "app.continuum.tv"
        minSdk = 26
        targetSdk = 30
        versionCode = (System.getenv("VERSION_CODE") ?: "3").toInt()
        versionName = System.getenv("VERSION_NAME") ?: "0.2.0"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_shared") } }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    buildFeatures { prefab = true }
    packaging { jniLibs { useLegacyPackaging = true } }
    // Release signing comes from environment variables in CI (see .github/workflows/release.yml).
    // Without them, release builds fall back to the debug key so anyone can build and install locally.
    signingConfigs {
        create("release") {
            val ks = System.getenv("CONTINUUM_KEYSTORE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("CONTINUUM_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("CONTINUUM_KEY_ALIAS")
                keyPassword = System.getenv("CONTINUUM_KEY_PASSWORD")
            } else initWith(getByName("debug"))
        }
    }
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("release") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation("com.android.ndk.thirdparty:openssl:1.1.1q-beta-1")
    // AirPlay video playback (progressive MP4 and HTTP Live Streaming)
    implementation("androidx.media3:media3-exoplayer:1.3.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.3.1")
}
