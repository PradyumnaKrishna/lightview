// SPDX-License-Identifier: GPL-3.0-or-later

// The read-only source contract, rclone crypt over any source, and the Drive client.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":engine:common"))
    // DriveHttp takes a request builder.
    api(libs.okhttp)
    implementation(libs.bouncycastle)
    // Android ships org.json, so only tests need the library itself.
    compileOnly(libs.org.json)

    testFixturesImplementation(libs.org.json)
    testImplementation(libs.org.json)
}

// The fake Drive for the app on the emulator: ./gradlew :engine:source:runFakeDrive --args="<folder> [port]"
tasks.register<JavaExec>("runFakeDrive") {
    classpath = sourceSets["testFixtures"].runtimeClasspath
    mainClass.set("in.onpy.lightview.engine.source.drive.FakeDriveMainKt")
}
