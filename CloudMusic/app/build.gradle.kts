plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }

val signingStorePassword = System.getenv("CLOUDMUSIC_KEYSTORE_PASSWORD")
val signingKeyAlias = System.getenv("CLOUDMUSIC_KEY_ALIAS")
val signingKeyPassword = System.getenv("CLOUDMUSIC_KEY_PASSWORD")
val signingKeystore = file("cloudmusic-upload.jks")
val hasStableSigning = signingKeystore.exists() &&
    !signingStorePassword.isNullOrBlank() &&
    !signingKeyAlias.isNullOrBlank() &&
    !signingKeyPassword.isNullOrBlank()

android {
    namespace = "ch.cloudmusic.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "ch.cloudmusic.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "0.3.0"
    }
    signingConfigs {
        if (hasStableSigning) {
            create("stable") {
                storeFile = signingKeystore
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }
    buildTypes {
        debug {
            if (hasStableSigning) signingConfig = signingConfigs.getByName("stable")
        }
        release {
            if (hasStableSigning) signingConfig = signingConfigs.getByName("stable")
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
 implementation(platform("androidx.compose:compose-bom:2024.12.01"))
 implementation("androidx.activity:activity-compose:1.10.0")
 implementation("androidx.documentfile:documentfile:1.0.1")
 implementation("androidx.compose.ui:ui")
 implementation("androidx.compose.material3:material3")
 implementation("androidx.compose.material:material-icons-extended")
 implementation("androidx.media3:media3-exoplayer:1.5.1")
 implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
 implementation("androidx.media3:media3-session:1.5.1")
 implementation("com.squareup.okhttp3:okhttp:4.12.0")
 implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
 implementation("com.google.guava:guava:33.3.1-android")
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}

// CloudMusic streaming optimization build trigger.
