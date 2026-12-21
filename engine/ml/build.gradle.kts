// SPDX-License-Identifier: GPL-3.0-or-later
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "in.onpy.lightview.engine.ml"
    compileSdk = 36

    defaultConfig {
        minSdk = 31
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.all { it.useJUnitPlatform() }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":engine:models"))
    // ONNX Runtime built with only the operators our models use: tools/onnxruntime/build.sh.
    implementation(files("libs/onnxruntime-android.aar"))
    // litert-api's manifest declares the vendor OpenCL libraries the GPU needs as optional.
    implementation(libs.litert)
    implementation(libs.litert.gpu)

    testImplementation(kotlin("test-junit5"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(kotlin("test"))
    // PeopleRunnersTest aligns faces as the analysis does.
    androidTestImplementation(project(":engine:core"))
}
