plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.2.0"
}

// Single source of truth for the extension version.
// versionName format for Aniyomi extensions-lib 16: "16.<patch>".
// versionCode must increase by 1 on every published update and must
// stay consistent with the generated repository index.
val extVersionName = "16.1"
val extVersionCode = 1

android {
    namespace = "eu.kanade.tachiyomi.animeextension.ar.midowitanime"
    compileSdk = 34

    defaultConfig {
        applicationId = "eu.kanade.tachiyomi.animeextension.ar.midowitanime"
        minSdk = 26
        targetSdk = 34
        versionCode = extVersionCode
        versionName = extVersionName
    }

    // Signing material is read only from environment variables.
    // Nothing secret is committed to this repository.
    val keystorePath = System.getenv("KEYSTORE_PATH")
    if (!keystorePath.isNullOrBlank()) {
        signingConfigs {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (!keystorePath.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // Provided by the Aniyomi app at runtime; compile-only here.
    compileOnly("com.github.aniyomiorg:extensions-lib:v16")
    compileOnly("com.squareup.okhttp3:okhttp:4.12.0")
    compileOnly("org.jsoup:jsoup:1.18.3")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    compileOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jsoup:jsoup:1.18.3")
    testImplementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // Needed so unit tests can instantiate the lib model classes.
    testImplementation("com.github.aniyomiorg:extensions-lib:v16")
}
