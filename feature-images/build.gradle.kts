plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "top.pietrasik.portcullis.feature.images"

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
    // :core-ui exposes Compose as api, which is what a screen here compiles against.
    implementation(project(":core-ui"))
    implementation(project(":core-images"))
    // The system picker rides in activity's result contracts.
    implementation(libs.androidx.activity.compose)
}
