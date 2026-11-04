// Root build: engine modules plus repository-wide formatting.
plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.sqldelight) apply false
    alias(libs.plugins.spotless)
}

spotless {
    kotlin {
        target("engine/**/src/**/*.kt", "app/android/app/src/**/*.kt")
        targetExclude("**/*.g.kt", "**/build/**")
        // Packages are in.onpy.lightview, and `in` is a Kotlin keyword written in
        // backticks, which ktlint's package-name rule rejects.
        ktlint(libs.versions.ktlint.get()).editorConfigOverride(mapOf("ktlint_standard_package-name" to "disabled"))
        licenseHeader("// SPDX-License-Identifier: GPL-3.0-or-later\n")
    }
    kotlinGradle {
        target("*.gradle.kts", "engine/**/*.gradle.kts", "app/android/**/*.gradle.kts")
        targetExclude("**/build/**")
        ktlint(libs.versions.ktlint.get())
    }
}
