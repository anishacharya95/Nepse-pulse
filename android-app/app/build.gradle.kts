plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release pipeline: Android versionCode 13 / versionName 1; Google Mobile Ads SDK 25.6.0.
// AdMob identifiers that already exist in this repository (see the Android CI
// workflows). Production values are never invented. Google's official test
// identifiers are used for every non-release build so development traffic can
// never be counted as invalid production traffic.
val admobProdAppId = "ca-app-pub-1565800134063497~9972330494"
val admobProdBannerUnit = "ca-app-pub-1565800134063497/8028868444"
val admobProdInterstitialUnit = "ca-app-pub-1565800134063497/1639379056"
val admobProdAppOpenUnit = "ca-app-pub-1565800134063497/9483086731"
val admobTestAppId = "ca-app-pub-3940256099942544~3347511713"
val admobTestBannerUnit = "ca-app-pub-3940256099942544/6300978111"
val admobTestInterstitialUnit = "ca-app-pub-3940256099942544/1033173712"
val admobTestAppOpenUnit = "ca-app-pub-3940256099942544/3419835294"

android {
    namespace = "com.nepsepulse.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nepsepulse.app"
        minSdk = 25
        targetSdk = 36
        versionCode = 13
        versionName = "1"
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
            buildConfigField("String", "ADMOB_INTERSTITIAL_UNIT_ID", "\"$admobTestInterstitialUnit\"")
            buildConfigField("String", "ADMOB_APP_OPEN_UNIT_ID", "\"$admobTestAppOpenUnit\"")
            manifestPlaceholders["admobAppId"] = admobTestAppId
        }
        release {
            buildConfigField("String", "ADMOB_BANNER_UNIT_ID", "\"$admobProdBannerUnit\"")
            buildConfigField("String", "ADMOB_INTERSTITIAL_UNIT_ID", "\"$admobProdInterstitialUnit\"")
            buildConfigField("String", "ADMOB_APP_OPEN_UNIT_ID", "\"$admobProdAppOpenUnit\"")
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

// Kotlin 2.5 compiler configuration; use the supported compilerOptions DSL.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Google Mobile Ads (AdMob) + User Messaging Platform for consent.
    implementation("com.google.android.gms:play-services-ads:25.6.0")
    implementation("com.google.android.ump:user-messaging-platform:4.0.0")
}

// Build trigger: Kotlin 2.5.0 toolchain and native ad placement verification.
