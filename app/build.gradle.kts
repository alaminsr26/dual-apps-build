plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Nomor build dari GitHub Actions supaya versi selalu naik (update tanpa uninstall).
// BUILD_NUMBER diisi workflow (nomor run + 100) supaya selalu di atas versi lama dari repo privat (≤ 46).
val buildNumber = (System.getenv("BUILD_NUMBER") ?: System.getenv("GITHUB_RUN_NUMBER"))?.toIntOrNull() ?: 1

android {
    namespace = "id.alamin.dualmerchant"
    compileSdk = 35

    defaultConfig {
        applicationId = "id.alamin.dualmerchant"
        minSdk = 28
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    signingConfigs {
        // Kunci tetap: APK baru bisa menimpa APK lama tanpa menghapus akun kedua.
        create("release") {
            // Kunci & sandi TIDAK disimpan di repo publik ini: diisi dari GitHub Secrets oleh workflow.
            storeFile = rootProject.file("signing/dualmerchant.jks")
            storePassword = System.getenv("DM_KEYSTORE_PASSWORD")
            keyAlias = "dualmerchant"
            keyPassword = System.getenv("DM_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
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
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // SDK resmi printer bawaan Sunmi (untuk tes printer dari akun utama/kedua)
    implementation("com.sunmi:printerlibrary:1.0.13")
    // SDK printer generasi baru (Sunmi V3 dst.), dipanggil secara dinamis
    implementation("com.sunmi:printerx:1.0.20")
    // Shizuku: perintah setara adb dari perangkat (memindah printer antar akun)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
