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
        versionCode = 5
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
        // targetSdk 28 is intentional (never published to Play).
        checkReleaseBuilds = false
        abortOnError = false
    }
}

// The Orbit Remote phone app travels inside Orbit as assets/OrbitRemote.apk, so phones get exactly the
// app that was built here and not a file somebody put on the TV.
val phoneApk = configurations.create("phoneApk") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

abstract class BundlePhoneApp : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val apk: ConfigurableFileCollection
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction fun run() {
        val file = apk.asFileTree.matching { include("**/*.apk") }.singleFile
        file.copyTo(out.get().file("OrbitRemote.apk").asFile, overwrite = true)
    }
}
val bundlePhoneApp = tasks.register<BundlePhoneApp>("bundlePhoneApp") { apk.from(phoneApk) }
androidComponents.onVariants { v ->
    v.sources.assets?.addGeneratedSourceDirectory(bundlePhoneApp, BundlePhoneApp::out)
}

dependencies {
    phoneApk(project(":remote", "phoneApk"))
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.core:core:1.16.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.webkit:webkit:1.12.1")
}
