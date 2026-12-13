plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.hcchess"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.hcchess"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    // Fixed key so every new build installs over the old one.
    signingConfigs {
        create("hcchess") {
            storeFile = file("hcchess.keystore")
            storePassword = "hcchess123"
            keyAlias = "hcchess"
            keyPassword = "hcchess123"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("hcchess") }
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("hcchess") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
