import com.android.build.api.variant.BuildConfigField

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "top.pietrasik.portcullis"

    compileSdk {
        version = release(libs.versions.sdkMajor.get().toInt()) {
            minorApiLevel = libs.versions.sdkCompileMinor.get().toInt()
        }
    }

    defaultConfig {
        applicationId = "top.pietrasik.portcullis"
        minSdk = libs.versions.sdkMajor.get().toInt()
        targetSdk = libs.versions.sdkMajor.get().toInt()
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            // A distinct application ID is a distinct sandbox.
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildToolsVersion = libs.versions.buildTools.get()

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core-network"))
    implementation(project(":core-auth"))
    implementation(project(":core-ui"))
    implementation(project(":feature-panel"))
    implementation(project(":feature-images"))
    implementation(project(":feature-servitor"))

    implementation(libs.dagger.hilt.android)
    ksp(libs.dagger.hilt.compiler)
    constraints {
        // Dagger 2.61 reads Kotlin metadata up to 2.4.0 at most (google/dagger#5415), so the
        // processor's copy is tied to the Kotlin version in use — the workaround the issue
        // recommends.
        add("ksp", libs.kotlin.metadata.jvm)
    }

    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    // Transitions.kt reads its swipe edges directly, so this is declared rather than inherited.
    implementation(libs.androidx.navigationevent)

    // Coil fetches artifacts through the app's OkHttpClient, so the DNS override and the cookie
    // jar reach them; :feature-panel takes the ImageLoader this module provides.
    implementation(libs.coil.network.okhttp)

    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.exoplayer)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)

    debugImplementation(libs.androidx.compose.ui.tooling)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.mockwebserver3)
    testImplementation(libs.mockwebserver3.junit5)
    testImplementation(libs.kotlinx.coroutines.test)
    // SignOut's portal check reads JSON, and android.jar's org.json throws "Stub!" off-device.
    testImplementation(libs.json)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// dev/build.sh leaves this on, so a debug APK is ungated unless the environment says otherwise.
val devUnlock = providers.environmentVariable("DEV_UNLOCK")
    .map { it.trim().lowercase() !in setOf("", "0", "false") }
    .orElse(true)

// The LAN address is product knowledge, so it is injected here rather than in :core-*.
androidComponents {
    onVariants {
        it.buildConfigFields?.put(
            "LAN_SERVER_IP",
            BuildConfigField(
                type = "String",
                value = "\"${providers.environmentVariable("PANEL_SERVER_IP").orElse("10.0.0.187").get()}\"",
                comment = "LAN address the DNS override points at",
            ),
        )
        it.buildConfigFields?.put(
            "DEV_UNLOCK",
            BuildConfigField(
                type = "Boolean",
                // The variable is ignored outside debug, so a release APK cannot ship a session
                // that anyone holding the phone can read.
                value = (it.buildType == "debug" && devUnlock.get()).toString(),
                comment = "Store the session ungated, so nothing asks for a biometric",
            ),
        )
    }
}
