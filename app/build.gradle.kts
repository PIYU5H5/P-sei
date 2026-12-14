import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
val hasReleaseKeystore = keystorePropertiesFile.exists()
if (hasReleaseKeystore) {
    FileInputStream(keystorePropertiesFile).use { keystoreProperties.load(it) }
}

android {
    namespace = "com.shoki.launcher"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.shoki.launcher"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "1.0.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                val storePath = keystoreProperties.getProperty("storeFile")
                if (!storePath.isNullOrBlank()) {
                    storeFile = rootProject.file(storePath)
                }
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Hard constraint: enable R8 full mode shrinking and resource shrinking for sub-2MB APK
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Uses release upload keystore when keystore.properties is configured; falls back to debug for local testing
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=kotlin.RequiresOptIn"
        )
    }

    buildFeatures {
        // Plain XML Views + ViewBinding. NO Jetpack Compose.
        viewBinding = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // HARD CONSTRAINT: ONLY allowed dependencies
    // 1. AndroidX Core KTX for Kotlin extension functions and WindowInsetsCompat
    implementation("androidx.core:core-ktx:1.12.0")

    // 2. AndroidX AppCompat for lifecycle-aware AppCompatActivity and theme management
    implementation("androidx.appcompat:appcompat:1.6.1")

    // 3. AndroidX RecyclerView for fast, recycled text app list with stable IDs
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // 4. Google Play Billing Library (8.0.0+ required by Google Play Store policy)
    implementation("com.android.billingclient:billing:8.0.0")

    // 5. Google Play In-App Updates (uses Play Store Binder IPC; requires no INTERNET permission)
    implementation("com.google.android.play:app-update-ktx:2.1.0")

    // NO Material Components library (com.google.android.material:material is intentionally omitted to stay sub-2MB)
    // NO Jetpack Compose
    // NO heavy third-party libraries
}

