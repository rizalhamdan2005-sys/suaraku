plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
}

android {
    namespace = "com.suaraku.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.suaraku.app"
        minSdk = 24
        targetSdk = 34
        // Naik otomatis tiap build di GitHub Actions, dipakai untuk cek update
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = build
        versionName = "1.$build"
        // tombol tes download update hanya ada di build branch tes
        resValue("bool", "tes_update", (System.getenv("GITHUB_REF_NAME") == "tes-fitur-baru").toString())
    }

    // Kunci tanda tangan tetap, supaya APK baru bisa menimpa yang lama.
    // Jangan jadikan repo ini public selama kunci ada di sini.
    signingConfigs {
        getByName("debug") {
            storeFile = file("suaraku.keystore")
            storePassword = "suaraku123"
            keyAlias = "suaraku"
            keyPassword = "suaraku123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // WebRTC untuk Android (build komunitas yang dirawat tim LiveKit, ada di Maven Central)
    implementation("io.github.webrtc-sdk:android:125.6422.07")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // notifikasi "teman masuk room"
    implementation(platform("com.google.firebase:firebase-bom:33.1.2"))
    implementation("com.google.firebase:firebase-messaging")
    // status online/offline real-time
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-database")
}
