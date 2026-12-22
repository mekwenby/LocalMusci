import java.util.Properties

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

val signingFile = rootProject.file(".signing/music-release.properties")
val musicSigning = Properties().apply { if (signingFile.isFile) signingFile.inputStream().use(::load) }
val envStoreFile = System.getenv("MUSIC_STORE_FILE")?.takeIf { it.isNotBlank() }
val hasSigning = signingFile.isFile || envStoreFile != null
val updateRepo = (project.findProperty("updateRepo") as String?)?.trim().takeUnless { it.isNullOrEmpty() } ?: "mekwenby/LocalMusci"
val updateManifestUrl = (project.findProperty("updateManifestUrl") as String?)?.trim().takeUnless { it.isNullOrEmpty() } ?: "https://oss.030399.xyz/localMusic.json"

android {
    namespace = "com.mek.carmusic"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mek.carmusic"
        minSdk = 30
        targetSdk = 35
        versionCode = 48
        versionName = "2.6.5"
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        buildConfigField("String", "UPDATE_MANIFEST_URL", "\"$updateManifestUrl\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    signingConfigs {
        if (hasSigning) create("production") {
            storeFile = if (envStoreFile != null) file(envStoreFile) else rootProject.file(musicSigning.getProperty("storeFile"))
            storePassword = if (envStoreFile != null) System.getenv("MUSIC_STORE_PASSWORD") else musicSigning.getProperty("storePassword")
            keyAlias = if (envStoreFile != null) System.getenv("MUSIC_KEY_ALIAS") else musicSigning.getProperty("keyAlias")
            keyPassword = if (envStoreFile != null) System.getenv("MUSIC_KEY_PASSWORD") else musicSigning.getProperty("keyPassword")
            storeType = "PKCS12"
        }
    }
    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = false
            if (hasSigning) signingConfig = signingConfigs.getByName("production")
        }
    }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-session:1.8.0")
    implementation("androidx.media3:media3-datasource:1.8.0")
    implementation("androidx.media3:media3-database:1.8.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    androidTestImplementation("androidx.test:runner:1.6.1")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
