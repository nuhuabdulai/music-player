import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

// Secrets are loaded from gitignored files — never commit real credentials.
//  - Signing:  keystore.properties (template: keystore.properties.example)
//  - API keys: local.properties    (key: jamendoClientId)
val keystoreProps = Properties()
val keystorePropertiesFile = rootProject.file("keystore.properties")
if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.inputStream().use { keystoreProps.load(it) }
}

fun signingProp(key: String, envVar: String): String =
    keystoreProps.getProperty(key) ?: System.getenv(envVar) ?: ""

val storeFilePath = signingProp("storeFile", "DHOPES_STORE_FILE")
val hasReleaseSigning = storeFilePath.isNotBlank()

val localProps = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localPropertiesFile.inputStream().use { localProps.load(it) }
}

android {
    namespace = "com.polymath.musicplayer"
    compileSdk = 34

    // One permanent signing key for ALL builds — updates then always install
    // over old versions without "uninstall first" errors. Credentials come
    // from gitignored keystore.properties or DHOPES_* environment variables;
    // builds fall back to the debug key when no release keystore is present.
    signingConfigs {
        if (hasReleaseSigning) {
            create("stable") {
                storeFile = file(storeFilePath)
                storePassword = signingProp("storePassword", "DHOPES_STORE_PASSWORD")
                keyAlias = signingProp("keyAlias", "DHOPES_KEY_ALIAS")
                keyPassword = signingProp("keyPassword", "DHOPES_KEY_PASSWORD")
            }
        }
    }

    defaultConfig {
        applicationId = "com.polymath.musicplayer"
        minSdk = 26
        targetSdk = 34
        versionCode = 53
        versionName = "1.35"

        buildConfigField(
            "String",
            "JAMENDO_CLIENT_ID",
            "\"${localProps.getProperty("jamendoClientId") ?: ""}\""
        )
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        debug {
            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("stable")
                            else signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("stable")
                            else signingConfigs.getByName("debug")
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
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.github.bumptech.glide:glide:4.16.0")
    implementation("com.google.code.gson:gson:2.10.1")
    val room = "2.6.1"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")
    val media3 = "1.3.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-common:$media3")
}
