plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "co.quodrumglas.mopidyandroid"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "co.quodrumglas.mopidyandroid"
        minSdk = 31
        targetSdk = 37
        versionCode = 3
        versionName = "0.1.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The release key lives outside the repo: its path, alias and passwords come
    // from ~/.gradle/gradle.properties. Without them the release build is simply
    // left unsigned, so a fresh clone still builds.
    val signingStoreFile = providers.gradleProperty("APPTRAFFICTAG_STORE_FILE").orNull
    val signingStorePassword = providers.gradleProperty("APPTRAFFICTAG_STORE_PASSWORD").orNull
    val signingKeyAlias = providers.gradleProperty("APPTRAFFICTAG_KEY_ALIAS").orNull
    val signingKeyPassword = providers.gradleProperty("APPTRAFFICTAG_KEY_PASSWORD").orNull
    val canSignRelease = !signingStoreFile.isNullOrBlank() &&
        !signingStorePassword.isNullOrBlank() &&
        !signingKeyAlias.isNullOrBlank() &&
        !signingKeyPassword.isNullOrBlank()

    signingConfigs {
        if (canSignRelease) {
            create("release") {
                storeFile = file(signingStoreFile)
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
            if (canSignRelease) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

base {
    archivesName.set("${rootProject.name}-v${android.defaultConfig.versionName}")
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    // Networking + data layer for the Mopidy JSON-RPC WebSocket client
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)

    // Image loading for cover art (Coil 3 + its OkHttp network fetcher)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    // Media session: OS media controls (shade/lock screen/QS), media keys,
    // and the MediaStyle notification powering the Live widget.
    implementation(libs.androidx.media)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.reorderable)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}