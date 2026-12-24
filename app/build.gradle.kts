plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.chaquopy)
}

android {
    namespace = "com.abhinavxt.newsforge"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.abhinavxt.newsforge"
        minSdk = 30
        targetSdk = 37
        // Overridden by the release workflow from the tag (v1.4.2 -> 1.4.2, 10402), so a
        // release build always says which tag it came from. Local builds keep these.
        versionCode = providers.gradleProperty("versionCode").orNull?.toInt() ?: 1
        versionName = providers.gradleProperty("versionName").orNull ?: "1.0"

        // Python 3.13 for Android is 64-bit only; every phone on API 30 sold since 2020 is.
        ndk { abiFilters += "arm64-v8a" }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Release signing comes from the environment, never from the repository: CI decodes the
    // keystore from a secret into a file and points these at it. Without them a release
    // build is left unsigned, which keeps local `assembleRelease` working as before.
    val keystorePath = providers.environmentVariable("NEWSFORGE_KEYSTORE").orNull
    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = providers.environmentVariable("NEWSFORGE_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("NEWSFORGE_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("NEWSFORGE_KEY_PASSWORD").get()
            }
        }
    }

    buildTypes {
        release {
            optimization {
                enable = true
            }
            if (keystorePath != null) signingConfig = signingConfigs.getByName("release")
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

// TickerForge, in src/main/python. Building needs Python 3.13 on the PATH.
chaquopy {
    defaultConfig {
        version = "3.13"
        pip {
            // The last FastAPI line that runs on pydantic 1: pydantic 2 has no Android build.
            install("fastapi==0.115.14")
            install("pydantic==1.10.26")
            install("uvicorn==0.34.3")
            install("websockets==15.0.1")
            install("kiteconnect==5.2.2")
            // The newest cryptography built for Android, and the pyOpenSSL that accepts it.
            install("cryptography==42.0.8")
            install("pyOpenSSL==24.2.1")
            install("python-dotenv==1.2.4")
            install("requests==2.34.2")
            install("beautifulsoup4==4.15.0")
            install("openpyxl==3.1.5")
        }
    }
}

ksp {
    // Export the schema so future migrations have a reference point to diff against.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.okhttp)
    // Declared explicitly rather than relied on transitively via lifecycle/room-ktx:
    // FeedFetcher uses suspendCancellableCoroutine directly.
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.browser)
    // Reader mode: pulls the article body out of a publisher page.
    implementation(libs.jsoup)
    // Article images in the reader. The OkHttp fetcher is picked up automatically.
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    // The home-screen widget.
    implementation(libs.glance.appwidget)
    // Ask NewsForge: Claude over the app's own data, with the reader's API key.
    implementation(libs.anthropic.java)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}