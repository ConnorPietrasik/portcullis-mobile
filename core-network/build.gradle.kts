plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "top.pietrasik.portcullis.core.network"

    compileSdk {
        version = release(libs.versions.sdkMajor.get().toInt()) {
            minorApiLevel = libs.versions.sdkCompileMinor.get().toInt()
        }
    }

    defaultConfig {
        minSdk = libs.versions.sdkMajor.get().toInt()
    }

    buildToolsVersion = libs.versions.buildTools.get()

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(libs.okhttp)
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.mockwebserver3.junit5)
    testRuntimeOnly(libs.junit.platform.launcher)
}
