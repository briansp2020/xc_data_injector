plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.hcseeder"

    // SDK levels mirror briansp2020/xc_training_app (a Flutter app): compileSdk/targetSdk 36,
    // minSdk 28. Health Connect itself only works at runtime on API 34+ (where it is part of
    // the framework); on lower API levels the app degrades gracefully via getSdkStatus().
    compileSdk = 36

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "com.example.hcseeder"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}

// New Kotlin Gradle DSL (Kotlin 2.x / AGP 9) — matches the training app's android/app/build.gradle.kts.
kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    // Health Connect client (latest stable). Requires compileSdk 36+ and AGP 8.9.1+.
    implementation("androidx.health.connect:connect-client:1.1.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Streaming JSON reader (so we don't load the 52 MB file fully into memory).
    implementation("com.google.code.gson:gson:2.11.0")
}
