import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.tcltv.sahne"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "com.yigitcan.matinee"
        minSdk = 26
        targetSdk = 35
        versionCode = 55
        versionName = "1.6.30"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    // TMDB's read-only token, for Continue watching artwork. Kept outside the project like the upload key; without it
    // the build still works and the row shows the apps' own artwork.
    val apiKeyFile = File(System.getProperty("user.home"), ".matinee-signing/api.properties")
    val tmdbToken = if (apiKeyFile.isFile) {
        Properties().apply { apiKeyFile.inputStream().use(::load) }.getProperty("tmdbReadToken").orEmpty()
    } else {
        ""
    }
    defaultConfig.buildConfigField("String", "TMDB_TOKEN", "\"$tmdbToken\"")

    // The AirPlay receiver is UxPlay's protocol library (C); see app/src/main/cpp/uxplay/SOURCE.txt.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    // The Play upload key lives outside the project so it can never be committed or shared with the source.
    val uploadKeyFile = File(System.getProperty("user.home"), ".matinee-signing/keystore.properties")
    signingConfigs {
        if (uploadKeyFile.isFile) {
            val props = Properties().apply { uploadKeyFile.inputStream().use(::load) }
            create("upload") {
                storeFile = File(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    // The same app built twice. Play updates its build itself and forbids apps to install updates any other way, so
    // only the build published on GitHub carries its own updater (src/github); src/play has a stand-in that does nothing.
    flavorDimensions += "distribution"
    productFlavors {
        create("play") { dimension = "distribution" }
        create("github") { dimension = "distribution" }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without the key the release is left unsigned, which neither installs nor uploads.
            signingConfig = signingConfigs.findByName("upload")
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
        buildConfig = true
    }

    // The in-app language switch needs every language on the device, so Play must not split by language.
    bundle {
        language {
            enableSplit = false
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Talks to the TV's own adb daemon over localhost for the one-time permission setup (Settings → Remote).
    implementation("dev.mobile:dadb:2.0.0")
    // Draws the phone remote's QR code.
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
}
