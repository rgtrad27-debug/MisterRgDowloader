plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.misterdownload.android"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.misterdownload.android"
        minSdk = 29
        targetSdk = 34
        versionCode = 2
        versionName = "0.7.0-android"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        jniLibs { useLegacyPackaging = true }
        // Kotlin Multiplatform linkdata from AndroidX jars; not used on Android
        resources {
            excludes += setOf(
                "commonMain/**", "nonJvmMain/**", "nativeMain/**", "jsMain/**",
                "wasmMain/**", "appleMain/**", "linuxMain/**", "mingwMain/**",
                "iosMain/**", "macosMain/**", "tvosMain/**", "watchosMain/**",
                "androidNativeMain/**",
                "META-INF/kotlin-project-structure-metadata.json",
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.fragment:fragment-ktx:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.github.junkfood02.youtubedl-android:library:0.17.4")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.17.4")
}
