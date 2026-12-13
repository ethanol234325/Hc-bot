plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ssbot"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ssbot"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    // Fixed key so every new build installs over the old one.
    signingConfigs {
        create("ssbot") {
            storeFile = file("ssbot.keystore")
            storePassword = "ssbot123"
            keyAlias = "ssbot"
            keyPassword = "ssbot123"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("ssbot") }
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("ssbot") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
