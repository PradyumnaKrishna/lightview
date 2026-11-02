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

    // The rclone bridge's native library, built by buildRcbridge below.
    sourceSets["main"].jniLibs.srcDir(
        layout.buildDirectory
            .dir("rcbridge/jni")
            .get()
            .asFile,
    )
}

// The read-only rclone bridge (engine/rcbridge, Go) built with gomobile; reruns only
// when its Go sources change. Needs Go, gomobile and the NDK; see tools/rcbridge/build.sh.
val buildRcbridge by tasks.registering(Exec::class) {
    val bridge = rootProject.file("engine/rcbridge")
    inputs.files(fileTree(bridge) { include("*.go", "go.mod", "go.sum") })
    inputs.file(rootProject.file("tools/rcbridge/build.sh"))
    outputs.dir(layout.buildDirectory.dir("rcbridge"))
    commandLine(rootProject.file("tools/rcbridge/build.sh").absolutePath)
}
tasks.named("preBuild") { dependsOn(buildRcbridge) }

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":engine:core"))
    implementation(libs.coroutines.core)
    implementation(libs.sqldelight.android.driver)
    implementation(libs.sqldelight.coroutines)
    api(libs.work.runtime)
    implementation(libs.datastore.preferences)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.inspector.frame)
    // Java bindings of the rclone bridge; the native part comes through jniLibs above.
    implementation(files(layout.buildDirectory.file("rcbridge/rcbridge.jar")).builtBy(buildRcbridge))

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(kotlin("test"))
    androidTestImplementation(libs.coroutines.test)
    androidTestImplementation(libs.work.testing)
}
