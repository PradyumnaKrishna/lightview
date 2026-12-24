// SPDX-License-Identifier: GPL-3.0-or-later
import java.security.MessageDigest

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

// Only LiteRT's AI packs, which the engine doesn't use, need Play's delivery. It brings a WorkManager
// that starts with the app, and crashes it once R8 has shrunk its database.
val withoutPlayDelivery =
    Action<ExternalModuleDependency> { exclude(group = "com.google.android.play") }

dependencies {
    api(project(":engine:models"))
    implementation(libs.onnxruntime.android)
    // litert-api's manifest declares the vendor OpenCL libraries the GPU needs as optional.
    implementation(libs.litert, withoutPlayDelivery)
    implementation(libs.litert.gpu, withoutPlayDelivery)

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

// Supply-chain guard: pin the exact Maven AAR bytes of every bundled native ML runtime.
val pinnedRuntimeAars =
    mapOf(
        "com.microsoft.onnxruntime:onnxruntime-android" to
            "d4d50660300ed2c4f38ffdfd5ab5bfa3a22f995f282dda24f42ea3ea55467b49",
        "com.google.ai.edge.litert:litert" to
            "13926c98f35417b6fe4f104f780ab869747b4a69f08a91ccd224013c6bf71615",
        "com.google.ai.edge.litert:litert-api" to
            "96faeff454aedd64c3cbe375c0b507b6732053cf4f36ea013ffe90755edd5b91",
        "com.google.ai.edge.litert:litert-gpu" to
            "9bf935660d3ba33c45e43345fe77b7f4cc0d8f63ec8e007e45994863254385b2",
    )

val verifyMlRuntimeChecksums =
    tasks.register("verifyMlRuntimeChecksums") {
        group = "verification"
        description = "Verifies SHA-256 digests of the bundled ML runtime AARs."
        val pinned = pinnedRuntimeAars
        val aars =
            configurations.named("releaseRuntimeClasspath").map { cfg ->
                cfg.resolvedConfiguration.resolvedArtifacts
                    .filter { it.extension == "aar" }
                    .associate { "${it.moduleVersion.id.group}:${it.moduleVersion.id.name}" to it.file }
            }
        doLast {
            val resolved = aars.get()
            for ((coord, expected) in pinned) {
                val file =
                    resolved[coord]
                        ?: throw GradleException("Expected ML runtime AAR not resolved: $coord")
                val actual =
                    MessageDigest
                        .getInstance("SHA-256")
                        .digest(file.readBytes())
                        .joinToString("") { "%02x".format(it) }
                if (actual != expected) {
                    throw GradleException(
                        "ML runtime checksum mismatch for $coord (${file.name}): expected $expected, got $actual",
                    )
                }
            }
        }
    }

tasks.named("preBuild") { dependsOn(verifyMlRuntimeChecksums) }
tasks.named("check") { dependsOn(verifyMlRuntimeChecksums) }
