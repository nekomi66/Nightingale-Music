import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

val signing = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "nya.nekomi.music.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "nya.nekomi.music.tv"
        // Genuinely supports Android 4.4 KitKat (API 19) smart TVs & set-top boxes.
        minSdk = 19
        targetSdk = 34
        versionCode = rootProject.extra["nightingaleVersionCode"] as Int
        versionName = rootProject.extra["nightingaleVersionName"] as String
        multiDexEnabled = true
    }

    signingConfigs {
        val store = signing.getProperty("storeFile")?.let { rootProject.file(it) }
        if (store != null && store.exists()) {
            create("release") {
                storeFile = store
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/*.version",
                "META-INF/*.kotlin_module",
                "DebugProbesKt.bin",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

base.archivesName.set("NightingaleTV")

dependencies {
    // Strictly API 19 (Android 4.4) compatible lightweight native Android libraries
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("androidx.multidex:multidex:2.0.1")

    // OkHttp 3.12 LTS explicitly built for Android 4.4 (API 19) with TLS 1.2 support
    implementation("com.squareup.okhttp3:okhttp:3.12.13")

    // Pure Java QR generator for Netease TV scan-to-login
    implementation("com.google.zxing:core:3.5.3")

    // Coroutines for non-blocking 60 FPS UI
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Crash reporting on the full platform (Java SDK keeps API 19 support).
    implementation("io.sentry:sentry:8.69.1")
}
