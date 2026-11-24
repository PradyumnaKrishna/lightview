// SPDX-License-Identifier: GPL-3.0-or-later
// Android side of the engine: document-tree source, Android catalog driver,
// settings, and WorkManager scheduling. No Flutter dependency; the app module
// adapts it to the UI.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "in.onpy.lightview.engine.android"
    compileSdk = 36

    defaultConfig {
        // Android 12: expedited work without foreground notifications, and the
        // document-tree APIs the source relies on.
        minSdk = 31
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":engine:core"))
    implementation(project(":engine:ml"))
    implementation(libs.coroutines.core)
    implementation(libs.sqldelight.android.driver)
    implementation(libs.sqldelight.coroutines)
    api(libs.work.runtime)
    implementation(libs.datastore.preferences)
    implementation(libs.lifecycle.process)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.inspector.frame)
    implementation(libs.play.services.auth)

    androidTestImplementation(testFixtures(project(":engine:core")))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(kotlin("test"))
    androidTestImplementation(libs.coroutines.test)
    androidTestImplementation(libs.work.testing)
}
