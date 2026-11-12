// SPDX-License-Identifier: GPL-3.0-or-later
pluginManagement {
    val flutterSdkPath =
        run {
            val properties = java.util.Properties()
            file("local.properties").inputStream().use { properties.load(it) }
            val flutterSdkPath = properties.getProperty("flutter.sdk")
            require(flutterSdkPath != null) { "flutter.sdk not set in local.properties" }
            flutterSdkPath
        }

    includeBuild("$flutterSdkPath/packages/flutter_tools/gradle")

    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// Versions must match gradle/libs.versions.toml at the repository root, whose
// engine build is included below.
plugins {
    id("dev.flutter.flutter-plugin-loader") version "1.0.0"
    id("com.android.application") version "9.1.0" apply false
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
}

include(":app")

// The library engine is built by the repository's root Gradle build; consuming it
// as a composite keeps one build directory and one set of versions for it.
includeBuild("../..") {
    dependencySubstitution {
        substitute(module("in.onpy.lightview:engine-android")).using(project(":engine:android"))
    }
}
