plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// AdMob identifiers that already exist in this repository (see the Android CI
// workflows). Production values are never invented. Google's official test
// identifiers are used for every non-release build so development traffic can
// never be counted as invalid production traffic.
val admobProdAppId = "ca-app-pub-1565800134063497~9972330494"
val admobProdBannerUnit = "ca-app-pub-1565800134063497/8028868444"
val admobTestAppId = "ca-app-pub-3940256099942544~3347511713"
val admobTestBannerUnit = "ca-app-pub-3940256099942544/6300978111"

android {
    namespace = "com.nepsepulse.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nepsepulse.app"
        minSdk = 25
        targetSdk = 36
        versionCode = 12
        versionName = "1.2"
        manifestPlaceholders["admobAppId"] = admobTestAppId
    }

    buildFeatures {
        buildConfig = true
    }

    // Keep javac and kotlinc on the same bytecode target for release and debug.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    signingConfigs {
        create("release") {
            val storePath = System.getenv("ANDROID_KEYSTORE_PATH")
            if (!storePath.isNullOrBlank()) {
                storeFile = file(storePath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            buildConfigField("String", "ADMOB_BANNER_UNIT_ID", "\"$admobTestBannerUnit\"")
            manifestPlaceholders["admobAppId"] = admobTestAppId
        }
        release {
            buildConfigField("String", "ADMOB_BANNER_UNIT_ID", "\"$admobProdBannerUnit\"")
            manifestPlaceholders["admobAppId"] = admobProdAppId
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (!System.getenv("ANDROID_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
}

dependencies {
    // Google Mobile Ads (AdMob) + User Messaging Platform for consent.
    implementation("com.google.android.gms:play-services-ads:23.6.0")
    implementation("com.google.android.ump:user-messaging-platform:3.1.0")
}
