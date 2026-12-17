plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Fixed signing key from the repository secrets (XENA_KEYSTORE_BASE64, decoded by the workflow into
// the file named by XENA_KEYSTORE, and XENA_KEYSTORE_PASSWORD). With the same key every new version
// installs over the previous one and keeps the settings.
val releaseKeystore: String? = System.getenv("XENA_KEYSTORE")

android {
    namespace = "com.ciccarelli.xena"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.alessandrociccarelli.xena"
        minSdk = 26
        targetSdk = 34
        versionCode = 21
        versionName = "0.13.3"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("XENA_KEYSTORE_PASSWORD")
                keyAlias = "xena"
                keyPassword = System.getenv("XENA_KEYSTORE_PASSWORD")
                storeType = "pkcs12"
            }
        }
    }

    // BuildConfig.APPLICATION_ID: the application ID differs from the namespace.
    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    // README screenshots (tools/screenshots, workflow screenshots.yml): only when XENA_SCREENSHOT_DIR is
    // set, the debug build also trusts the throwaway certificate of the local test server.
    System.getenv("XENA_SCREENSHOT_DIR")?.let { dir ->
        sourceSets.getByName("debug") {
            res.srcDir("$dir/res")
            manifest.srcFile("$dir/AndroidManifest.xml")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    // Playback over the OkHttp client of the app, which applies the personal certificate. Apache-2.0.
    implementation("androidx.media3:media3-datasource-okhttp:1.4.1")
    // The queue: rows moved by dragging and removed by swiping (ItemTouchHelper). Apache-2.0.
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // PROPFIND for WebDAV: Android's HttpURLConnection refuses methods it does not know. Apache-2.0.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
}
