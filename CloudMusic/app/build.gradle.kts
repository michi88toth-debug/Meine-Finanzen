plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }
android { namespace = "ch.cloudmusic.app"; compileSdk = 35; defaultConfig { applicationId = "ch.cloudmusic.app"; minSdk = 26; targetSdk = 35; versionCode = 2; versionName = "0.2.0" }; compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }; kotlinOptions { jvmTarget = "17" }; buildFeatures { compose = true } }
dependencies {
 implementation(platform("androidx.compose:compose-bom:2024.12.01"))
 implementation("androidx.activity:activity-compose:1.10.0")
 implementation("androidx.documentfile:documentfile:1.0.1")
 implementation("androidx.compose.ui:ui")
 implementation("androidx.compose.material3:material3")
 implementation("androidx.compose.material:material-icons-extended")
 implementation("androidx.media3:media3-exoplayer:1.5.1")
 implementation("androidx.media3:media3-session:1.5.1")
 implementation("com.squareup.okhttp3:okhttp:4.12.0")
 implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
 implementation("com.google.guava:guava:33.3.1-android")
 implementation("com.mpatric:mp3agic:0.9.1")
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
