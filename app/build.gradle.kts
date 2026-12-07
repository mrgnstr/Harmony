plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// Debug options (Settings > Debug, the cover overlay): always in debug builds, off in release unless built with -PdebugOptions=true
// (a release build for judging performance with the switches in it).
val releaseDebugOptions = (project.findProperty("debugOptions") as String?) == "true"

android {
    namespace = "com.mrgnstr.harmony"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.mrgnstr.harmony"
        minSdk = 24
        targetSdk = 37
        versionCode = 2
        versionName = "0.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // The release key lives outside the repo: harmonyRelease* in ~/.gradle/gradle.properties locally, HARMONY_RELEASE_* env
        // vars in CI. Every published APK must carry it, or it will not install over the previous release.
        fun secret(name: String) = (project.findProperty("harmonyRelease$name") as String?)
            ?: System.getenv("HARMONY_RELEASE_" + name.replace(Regex("(?<=.)(?=[A-Z])"), "_").uppercase())
        val storePath = secret("StoreFile")?.takeIf { it.isNotBlank() }
        if (storePath != null) {
            create("release") {
                storeFile = file(storePath)
                storePassword = secret("StorePassword")
                keyAlias = secret("KeyAlias")
                keyPassword = secret("KeyPassword")
            }
        } else if (project.findProperty("requireReleaseKey") == "true") {
            // The release workflow passes -PrequireReleaseKey=true: a published APK signed with a throwaway key would strand every install.
            throw GradleException("No release key: set harmonyReleaseStoreFile or HARMONY_RELEASE_STORE_FILE")
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "DEBUG_OPTIONS", "true")
        }
        release {
            buildConfigField("boolean", "DEBUG_OPTIONS", releaseDebugOptions.toString())
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Phones only: LiteRT's x86_64 library (8 MB) is for the emulator, which runs debug builds.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            // Without the release key (a fresh checkout) the debug key signs it, so it still builds and installs for testing.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // java.time etc. on API 25
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Stored uncompressed: installed apps keep their APK, and LiteRT can read the model from it in place.
    androidResources { noCompress += "tflite" }

    sourceSets["androidTest"].assets.srcDir("schemas")
    // Beat This! references for BeatThisDeviceTest, when present (made by tools/beatthis/reference.py; see the test).
    sourceSets["androidTest"].assets.srcDir("build/beatthis-assets")

    testOptions { unitTests.isReturnDefaultValues = true }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.materialkolor)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.profileinstaller)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    implementation(libs.coil.compose)
    implementation(libs.androidx.palette)
    implementation(libs.haze)
    implementation(libs.haze.blur)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)

    // Beat This! (core/tempo/BeatThis.kt), on the CPU.
    implementation(libs.litert)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.datastore.preferences)
    ksp(libs.androidx.room.compiler)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
