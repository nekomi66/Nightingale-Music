import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val hostOs = System.getProperty("os.name").lowercase()
val isWindows = hostOs.contains("win")
val isLinux = hostOs.contains("linux")
val ffmpegClassifier = when {
    isWindows -> "windows-x86_64"
    isLinux -> "linux-x86_64"
    else -> "linux-x86_64"
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":sharedUi"))

    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    implementation("com.squareup.okhttp3:okhttp:5.0.0-alpha.14")
    implementation("org.json:json:20240303")
    implementation("com.google.zxing:core:3.5.3")

    // Crash reporting on desktop.
    implementation("io.sentry:sentry:8.69.1")

    // Bundled native FFmpeg decoder for MP3/FLAC/AAC/M4A/OGG/OPUS/WAV/DASH streams
    // Works out-of-the-box on both Windows x64 and Linux x64 with zero system codec setup.
    implementation("org.bytedeco:ffmpeg:6.1.1-1.5.10")
    implementation("org.bytedeco:ffmpeg:6.1.1-1.5.10:$ffmpegClassifier")
}

compose.desktop {
    application {
        mainClass = "io.github.nekomi66.nightingale.desktop.MainKt"

        jvmArgs(
            "-Dfile.encoding=UTF-8",
            "-Dsun.java2d.opengl=true",
        )

        // Package builders (especially Windows EXE) require MAJOR.MINOR.BUILD,
        // while the shared Android/desktop versionName may be "1.20.1".
        val desktopVersion = ((rootProject.extra["nightingaleVersionName"] as? String) ?: "1.20.1").let { raw ->
            val parts = raw.split('.')
            if (parts.size >= 3) raw else raw + ".0".repeat(3 - parts.size)
        }

        nativeDistributions {
            targetFormats(
                TargetFormat.Exe,
                TargetFormat.Deb,
                TargetFormat.Rpm,
            )

            packageName = if (isLinux) "nightingale-music" else "Nightingale Music"
            packageVersion = desktopVersion
            description = "Nightingale Music - Open-source multi-source lossless music player by Nekomi"
            vendor = "Nekomi"
            copyright = "Copyright (c) 2026 Nekomi - GPL-3.0"

            includeAllModules = true

            windows {
                iconFile.set(project.file("src/main/resources/icon.ico"))
                menu = true
                menuGroup = "Nightingale Music"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "a6c4e89b-2c4d-4f6a-9c52-8e4d3a7f2190"
            }

            linux {
                iconFile.set(project.file("src/main/resources/icon.png"))
                packageName = "nightingale-music"
                debPackageVersion = desktopVersion
                rpmPackageVersion = desktopVersion
                menuGroup = "AudioVideo;Audio;Music;Player;"
                appCategory = "AudioVideo"
                shortcut = true
            }
        }
    }
}
