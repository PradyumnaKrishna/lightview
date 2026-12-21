// SPDX-License-Identifier: GPL-3.0-or-later

// The media parsers: tags, previews and places, read from a source's bytes. No database.
// metadata-extractor's keep rule ships in the jar (META-INF/proguard), so R8 applies it wherever the parsers go.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":engine:source"))
    implementation(libs.metadata.extractor)

    testImplementation(testFixtures(project(":engine:source")))
}
