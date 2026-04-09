plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.seedvault"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.seedvault"
        // API 28 (Android 9) is the floor for two reasons:
        //  1. KeyGenParameterSpec.Builder.setIsStrongBoxBacked(true) is API 28+,
        //     letting us request the dedicated secure element (StrongBox) when
        //     the device has one.
        //  2. ClipboardManager.clearPrimaryClip() is API 28+, used to wipe
        //     the bearer token from the clipboard after copy.
        minSdk = 28
        targetSdk = 34
        // Bump versionCode on every change that you want to be installable
        // as an update over a previously-installed APK; bump versionName for
        // anything user-visible. The Home screen surfaces versionName so you
        // can confirm at a glance which build is on the device.
        versionCode = 4
        versionName = "1.0.4"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        // Generates BuildConfig.VERSION_NAME / VERSION_CODE so the UI can
        // display the running APK's version. Disabled by default in AGP 8+.
        buildConfig = true
    }

    packaging {
        jniLibs {
            keepDebugSymbols += "**/libandroidx.graphics.path.so"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.androidx.biometric)
    implementation(libs.bip39)
    implementation(libs.gson)

    debugImplementation(libs.androidx.compose.ui.tooling)

    // Unit tests (JVM + Robolectric)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.test.core)

    // Instrumented tests (device/emulator)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// Force all configurations to use our declared espresso version.
// Older transitive espresso versions lack Android 16 (API 36) support.
configurations.configureEach {
    resolutionStrategy {
        force("androidx.test.espresso:espresso-core:${libs.versions.espresso.get()}")
    }
}
