plugins {
    id("com.android.application")
}

android {
    namespace = "dev.orbit.remote"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.orbit.remote"
        minSdk = 26   // notification channels
        targetSdk = 35
        versionCode = 3
        versionName = "1.2.0"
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

    // Code that both apps use: update check, certificate pinning.
    sourceSets.getByName("main").kotlin.directories.add("../shared/src")

    packaging {
        // Kotlin's descriptions of itself, for a reflection library that isn't used here.
        resources.excludes += setOf("kotlin/**", "DebugProbesKt.bin", "META-INF/*.version")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

// Orbit on the TV carries this app and hands it to phones ("Get the app"), see app/build.gradle.kts.
val phoneApk = configurations.create("phoneApk") {
    isCanBeConsumed = true
    isCanBeResolved = false
}
androidComponents {
    onVariants(selector().withBuildType("release")) { v ->
        artifacts.add(phoneApk.name, v.artifacts.get(com.android.build.api.artifact.SingleArtifact.APK))
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
