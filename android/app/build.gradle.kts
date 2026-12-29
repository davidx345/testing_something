plugins {
    id("com.android.application")
    id("dev.flutter.flutter-gradle-plugin")
}
android {
    namespace = "com.ambient.android"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.ambient.android"
        minSdk = 33
        targetSdk = 35
        ndk { abiFilters += "arm64-v8a" }
        versionCode = flutter.versionCode
        versionName = flutter.versionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets.getByName("androidTest").java.srcDir("../../tests")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
flutter { source = "../.." }
dependencies {
    implementation(project(":display-backend"))
    implementation(project(":shell-session"))
    implementation(project(":agent-core"))
    implementation("com.google.android.gms:play-services-auth-api-phone:18.3.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    // Added for the JVM tests of the pure pairing parser (android/app/src/test/...).
    testImplementation("junit:junit:4.13.2")
}
