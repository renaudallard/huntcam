plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "it.allard.huntcam"
    compileSdk = 36

    defaultConfig {
        applicationId = "it.allard.huntcam"
        minSdk = 31
        targetSdk = 36
        versionCode = 10
        versionName = "2026.11.1"

        // The cameras' own apps only ship arm64 code: libVLC's other ABIs
        // would only make the APK larger.
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        create("release") {
            val path = providers.gradleProperty("HUNTCAM_KEYSTORE_PATH").orNull
            val keystoreFile = path?.let { file(it) }
            if (keystoreFile != null && keystoreFile.isFile) {
                storeFile = keystoreFile
                storePassword = providers.gradleProperty("HUNTCAM_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.gradleProperty("HUNTCAM_KEY_ALIAS").orNull
                keyPassword = providers.gradleProperty("HUNTCAM_KEY_PASSWORD").orNull
                enableV2Signing = true
                enableV3Signing = true
            } else if (path != null) {
                logger.warn("HUNTCAM_KEYSTORE_PATH=$path does not exist; release will be unsigned.")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            val releaseSigning = signingConfigs.getByName("release")
            if (releaseSigning.storeFile != null) {
                signingConfig = releaseSigning
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // Lets Android 13 and newer offer HuntCam's languages in the app's settings.
    androidResources {
        generateLocaleConfig = true
    }

    // AppLog goes to android.util.Log, a stub on the JVM: let it do nothing.
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

androidComponents {
    onVariants { variant ->
        variant.outputs
            .filterIsInstance<com.android.build.api.variant.impl.VariantOutputImpl>()
            .forEach { output ->
                output.outputFileName.set(output.versionName.map { "huntcam-$it.apk" })
            }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")

    // Live view: the camera streams on port 8192 and its own app plays
    // that stream through libVLC, so use the same player.
    implementation("org.videolan.android:libvlc-all:3.7.8")
    // libVLC drags in Fragment 1.0.0 through legacy-support-v4, too old for
    // the activity result API the permission request uses.
    implementation("androidx.fragment:fragment:1.3.6")

    testImplementation("junit:junit:4.13.2")
    // android.jar only has stubs of org.json; unit tests need the real one.
    testImplementation("org.json:json:20260814")
}
