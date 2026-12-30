plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Conditionally apply Firebase plugins when real google-services.json is present
// (provided locally or decoded from GitHub Secrets in CI).
val hasGoogleServices = file("google-services.json").exists()
if (hasGoogleServices) {
    apply(plugin = "com.google.gms.google-services")
    apply(plugin = "com.google.firebase.crashlytics")
}

android {
    namespace = "com.modeguard.aod"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.modeguard.aod"
        minSdk = 27
        targetSdk = 34
        versionCode = 11
        versionName = "2.1.5"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("ANDROID_KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank() && file(keystorePath).exists()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            val debugStore = System.getenv("ANDROID_DEBUG_KEYSTORE_PATH")
            if (!debugStore.isNullOrBlank() && file(debugStore).exists()) {
                signingConfig = signingConfigs.create("ciDebug") {
                    storeFile = file(debugStore)
                    storePassword = System.getenv("ANDROID_DEBUG_KEYSTORE_PASSWORD") ?: "android"
                    keyAlias = System.getenv("ANDROID_DEBUG_KEY_ALIAS") ?: "androiddebugkey"
                    keyPassword = System.getenv("ANDROID_DEBUG_KEY_PASSWORD") ?: "android"
                }
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val releaseConfig = signingConfigs.findByName("release")
            if (releaseConfig?.storeFile != null) {
                signingConfig = releaseConfig
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.android.billingclient:billing-ktx:7.0.0")

    // Security & encrypted local entitlement cache
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Background watchdog & offline-first sync queue
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // Canonical E.164 phone number normalization
    implementation("com.googlecode.libphonenumber:libphonenumber:8.13.45")

    // Coroutines for Firebase Tasks & async workers
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")

    // Firebase BOM (Auth, Firestore, Functions, Remote Config, Crashlytics)
    implementation(platform("com.google.firebase:firebase-bom:33.5.1"))
    implementation("com.google.firebase:firebase-auth-ktx")
    implementation("com.google.firebase:firebase-firestore-ktx")
    implementation("com.google.firebase:firebase-functions-ktx")
    implementation("com.google.firebase:firebase-config-ktx")
    implementation("com.google.firebase:firebase-crashlytics-ktx")

    // Unit testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
