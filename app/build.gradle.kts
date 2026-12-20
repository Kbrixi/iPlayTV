plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.straxio.iptv"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.straxio.iptv"
        minSdk = 23
        targetSdk = 34
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    // Deux APK : 32 bits (Formuler et la plupart des box) et 64 bits (box Google TV récentes).
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = false
        }
    }

    // Clé de signature fixe : les mises à jour s'installent par-dessus
    // l'ancienne version sans avoir à désinstaller.
    signingConfigs {
        create("fixed") {
            storeFile = file("../keystore/iptv.jks")
            storePassword = "formuler-iptv"
            keyAlias = "iptv"
            keyPassword = "formuler-iptv"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    val media3 = "1.5.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.core:core:1.13.1")
    implementation("io.coil-kt:coil:2.6.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    // Décodeur FFmpeg : son Dolby (AC3/E-AC3), DTS, TrueHD… que la box ne décode pas toujours.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")
}
