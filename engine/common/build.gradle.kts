// SPDX-License-Identifier: GPL-3.0-or-later

// What every engine module may use: logging, JSON, bytes, files, preferences. Imports nothing in the engine.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    // Basics hands out dispatchers.
    api(libs.coroutines.core)
    // Android ships org.json, so only tests need the library itself.
    compileOnly(libs.org.json)

    testFixturesImplementation(libs.org.json)
    testImplementation(libs.org.json)
}
