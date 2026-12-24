// SPDX-License-Identifier: GPL-3.0-or-later
import java.util.Properties

plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

// Release signing comes from an untracked key.properties (Flutter's documented setup), or the file
// LIGHTVIEW_KEY_PROPERTIES names; see docs/developer/release.md. Without one a release build fails:
// an APK signed with another key could not update an installed one.
val keyProperties =
    System.getenv("LIGHTVIEW_KEY_PROPERTIES")?.let(::File) ?: rootProject.file("key.properties")
val keystoreProperties =
    Properties().apply {
        keyProperties.takeIf { it.exists() }?.inputStream()?.use(::load)
    }

android {
    namespace = "in.onpy.lightview"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "in.onpy.lightview"
        // The engine needs Android 12.
        minSdk = 31
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    signingConfigs {
        if (keystoreProperties.isNotEmpty()) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        // Debug builds are signed with the debug key, which can't update a release install, and need an
        // OAuth client of their own; a separate package keeps both on one phone.
        debug {
            applicationIdSuffix = ".dev"
        }
        release {
            signingConfig = signingConfigs.findByName("release")
        }
    }
}

// flutter build passes --obfuscate and --split-debug-info as these properties. Without them libapp.so
// carries Dart's symbols, larger and with the code's names.
val splitDebugInfo = findProperty("split-debug-info") != null && findProperty("dart-obfuscation") == "true"

tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    val missing = keystoreProperties.isEmpty
    val path = keyProperties.path
    doFirst {
        if (missing) throw GradleException("No release signing key: $path is missing. See docs/developer/release.md.")
        if (!splitDebugInfo) {
            throw GradleException(
                "A release build needs --obfuscate --split-debug-info=<dir>. See docs/developer/release.md.",
            )
        }
    }
}

// arm64 only: the other architectures' uncompressed ONNX Runtime and Flutter libraries would more than
// double the APK. Flutter ignores abiFilters, so the others are left out when packaging.
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.packaging.jniLibs.excludes
            .addAll(listOf("lib/armeabi-v7a/**", "lib/x86/**", "lib/x86_64/**"))
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}

dependencies {
    // Substituted with the engine project from the repository root (see settings.gradle.kts).
    implementation("in.onpy.lightview:engine-android")
    implementation("androidx.biometric:biometric:1.1.0")
    // Google's consent screen opens in a Custom Tab, which the app closes when Google answers.
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.lifecycle:lifecycle-process:2.11.0")
}
