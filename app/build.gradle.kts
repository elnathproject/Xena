plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Firma fissa: la chiave arriva dai segreti del repository (XENA_KEYSTORE_BASE64, decodificata dal
// workflow in un file indicato da XENA_KEYSTORE, e XENA_KEYSTORE_PASSWORD). Con la stessa chiave
// ogni nuova versione si installa sopra la precedente, conservando impostazioni e chiavi S3.
val releaseKeystore: String? = System.getenv("XENA_KEYSTORE")

android {
    namespace = "com.ciccarelli.xena"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ciccarelli.xena"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "0.2.0"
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

    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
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
    testImplementation("junit:junit:4.13.2")
}
