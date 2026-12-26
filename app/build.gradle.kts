plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pgfitcoach.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pgfitcoach.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "1.5.5"

        // Default OTA manifest URLs (baked in so Check for Update works out of the box)
        buildConfigField("String", "DEFAULT_OTA_URL", "\"https://raw.githubusercontent.com/venomzza/pg-fitcoach/main/update.json\"")
        buildConfigField("String", "BUNDLE_OTA_URL", "\"https://raw.githubusercontent.com/venomzza/pg-fitcoach/main/bundle.json\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ""
            isDebuggable = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    applicationVariants.all {
        val variant = this
        outputs.all {
            val outputImpl = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            outputImpl.outputFileName = "PGFitCoach-v${variant.versionName}.apk"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
}
