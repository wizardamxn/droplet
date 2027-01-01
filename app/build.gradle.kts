plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.droplet.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.droplet.launcher"
        minSdk = 28
        // Android lets only apps made for Android 9 or older switch Wi-Fi, and for Android 12 or older switch Bluetooth.
        // Google Play needs a newer number: with one, both switches open the phone's own page instead.
        targetSdk = 28
        versionCode = 20
        versionName = "0.10.5"
    }

    lint {
        disable += "ExpiredTargetSdkVersion"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
