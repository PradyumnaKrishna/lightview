// SPDX-License-Identifier: GPL-3.0-or-later

// The model packs, their downloads and the ports the inference runtimes implement.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":engine:common"))
    implementation(libs.okhttp)
    implementation(libs.coroutines.core)
    // Android ships org.json, so only tests need the library itself.
    compileOnly(libs.org.json)

    testFixturesImplementation(libs.org.json)
    testImplementation(libs.org.json)
}
