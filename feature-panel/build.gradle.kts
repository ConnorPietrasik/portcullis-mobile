plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "top.pietrasik.portcullis.feature.panel"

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
    api(project(":core-network"))
    // The composer's picture and clip doors: the shrink at create's gates, the export that scales a
    // source clip, and the picker's result contracts.
    implementation(project(":core-images"))
    implementation(project(":core-video"))
    implementation(libs.androidx.activity.compose)

    // The generated models are @Serializable and carry JsonElement in their
    // public API, so consumers need the library on their compile classpath.
    api(libs.kotlinx.serialization.json)
    // QueueLimit keeps the phone's own choice of queue page on disk.
    implementation(libs.androidx.datastore.preferences)
    // GenScreen carries ImageLoader and MediaSource.Factory in its signature, so consumers
    // need them on their compile classpath.
    api(libs.coil.compose.core)
    api(libs.media3.exoplayer)
    implementation(libs.media3.ui.compose)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.mockwebserver3.junit5)
    testRuntimeOnly(libs.junit.platform.launcher)
}
