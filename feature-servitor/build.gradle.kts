plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "top.pietrasik.portcullis.feature.servitor"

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
    // Shrinking a picked picture before upload.
    implementation(project(":core-images"))
    // ServitorApi answers with core-network's Poll, so consumers compile against it too.
    api(project(":core-network"))

    // The file picker rides in activity's result contracts.
    implementation(libs.androidx.activity.compose)
    // The generated models are @Serializable and carry JsonElement in their
    // public API, so consumers need the library on their compile classpath.
    api(libs.kotlinx.serialization.json)
    // Bodies' public constructor takes a DataStore, so consumers compile against it too.
    api(libs.androidx.datastore.preferences)
    // Thumbs are fetched through Coil, versioned by the listing row and revalidated by ETag.
    api(libs.coil.compose.core)
    implementation(libs.markdown.m3)
    implementation(libs.markdown.code)
    // The table reads the renderer's parse directly, so name the parser rather than rely on transitivity.
    implementation(libs.intellij.markdown)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.mockwebserver3.junit5)
    testRuntimeOnly(libs.junit.platform.launcher)
}
