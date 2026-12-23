// Aplikasi tiruan untuk simulasi di emulator. Tidak dipakai di Sunmi.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "id.sim.fakemerchant"
    compileSdk = 35

    defaultConfig {
        minSdk = 28
        targetSdk = 34
        versionCode = 1
        versionName = "sim"
    }

    buildFeatures {
        resValues = true
    }

    flavorDimensions += "app"
    productFlavors {
        create("grab") {
            dimension = "app"
            applicationId = "com.grab.merchant"
            resValue("string", "app_name", "GrabMerchant")
        }
        create("gofood") {
            dimension = "app"
            applicationId = "com.gojek.resto"
            resValue("string", "app_name", "GoFood Merchant")
        }
        create("printer") {
            dimension = "app"
            applicationId = "com.sunmi.printerservice.sim"
            resValue("string", "app_name", "Sunmi Printer (tiruan)")
        }
        create("shopee") {
            dimension = "app"
            applicationId = "com.shopeepay.merchant.id"
            resValue("string", "app_name", "Shopee Partner")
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
