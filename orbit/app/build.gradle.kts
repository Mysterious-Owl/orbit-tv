plugins {
    id("com.android.application")
}

android {
    namespace = "dev.orbit.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.orbit.launcher"
        minSdk = 28
        // The TV runs Android 9 (API 28). Targeting 28 keeps simple file access
        // to the Download folder for files sent from the phone.
        targetSdk = 28
        versionCode = 3
        versionName = "0.3.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Personal sideloaded app: sign with the local debug key.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // targetSdk 28 is intentional (never published to Play).
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.core:core:1.16.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.webkit:webkit:1.12.1")
}
