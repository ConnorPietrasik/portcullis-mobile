plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "top.pietrasik.portcullis.core.ui"

    compileSdk {
        version = release(libs.versions.sdkMajor.get().toInt()) {
            minorApiLevel = libs.versions.sdkCompileMinor.get().toInt()
        }
    }

    defaultConfig {
        minSdk = libs.versions.sdkMajor.get().toInt()
    }

    buildFeatures {
        compose = true
    }

    buildToolsVersion = libs.versions.buildTools.get()

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // api so feature modules do not re-declare the BOM.
    api(platform(libs.androidx.compose.bom))
    api(project(":core-network"))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.material3)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}
