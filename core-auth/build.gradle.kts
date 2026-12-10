plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "top.pietrasik.portcullis.core.auth"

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
    // The unlock flow is part of :core-auth's surface, so it is exposed rather than hidden.
    api(libs.androidx.biometric)

    testImplementation(libs.json)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.mockwebserver3.junit5)
    testRuntimeOnly(libs.junit.platform.launcher)
}
