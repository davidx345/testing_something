plugins {
    // AGP 9 has built-in Kotlin support; the org.jetbrains.kotlin.android plugin
    // must NOT be applied here (it fails outright on AGP 9).
    id("com.android.application")
}

android {
    namespace = "com.ambient.ussdtest"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ambient.ussdtest"
        minSdk = 33
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // This is a throwaway diagnostic build; aborting on style is not useful.
        abortOnError = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    testImplementation("junit:junit:4.13.2")
}
