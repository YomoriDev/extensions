plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "eu.kanade.tachiyomi.extension.es.olympusscanlation"
    compileSdk = 36

    defaultConfig {
        applicationId = "eu.kanade.tachiyomi.extension.es.olympusscanlation"
        minSdk = 26
        targetSdk = 36
        // Must be higher than the published one (17) for the app to offer the update
        versionCode = 18
        // The lib version the app checks comes from the tachiyomix.extensionLib entry in the manifest
        versionName = "1.4.18"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Debug-signed here. The publish script signs it with the Yomori keystore before it goes out.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Provided by the app at runtime: the manga source API and the network helpers
    compileOnly(files("../libs/zentu-source-api.jar", "../libs/zentu-core-common.jar"))
    compileOnly("org.jetbrains.kotlin:kotlin-stdlib:2.4.20")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    compileOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    compileOnly("com.squareup.okhttp3:okhttp:5.3.2")
    compileOnly("org.jsoup:jsoup:1.23.2")
    compileOnly("org.jspecify:jspecify:1.0.0")
    compileOnly("io.reactivex:rxjava:1.3.8")
    compileOnly("androidx.preference:preference-ktx:1.2.1")
    compileOnly("com.github.mihonapp:injekt:91edab2317")
}
