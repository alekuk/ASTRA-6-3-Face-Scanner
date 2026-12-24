plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.astra.facescanner"
    compileSdk = 35
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // Постоянный ключ подписи приходит из CI (секрет SIGNING_KEY); без него — обычный debug-ключ.
    System.getenv("SIGNING_STORE")?.takeIf { it.isNotEmpty() }?.let { path ->
        signingConfigs.getByName("debug") {
            storeFile = file(path)
            storeType = "PKCS12"
            storePassword = System.getenv("SIGNING_PASSWORD")
            keyAlias = "astra"
            keyPassword = System.getenv("SIGNING_PASSWORD")
        }
    }
    defaultConfig {
        applicationId = "com.astra.facescanner"
        minSdk = 23
        // Только архитектуры телефонов: так APK заметно меньше.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            // Только для тестов на эмуляторе: gradle -Pemulator ...
            if (project.hasProperty("emulator")) abiFilters += "x86_64"
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        targetSdk = 35
        versionCode = 22
        versionName = "1.21"
    }
}
dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.10.0")
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
