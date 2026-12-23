pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "DualMerchant"
include(":app")

// Aplikasi tiruan untuk simulasi di emulator (tidak ikut di APK utama)
include(":fakemerchant")
project(":fakemerchant").projectDir = file("sim/fakemerchant")
