// Platform-independent engine: source contract, catalog, scanner, download budget.
// Plain JVM so it is tested on the development machine; Android-specific pieces
// (RSAF source, WorkManager, decoders) live in a separate module that depends on it.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(17)
}

sqldelight {
    databases {
        create("CatalogDatabase") {
            packageName.set("in.onpy.lightview.engine.catalog.db")
            // Android 11 (API 30) ships SQLite 3.28; stay within 3.24 features.
            dialect(libs.sqldelight.dialect.sqlite324)
        }
    }
}

dependencies {
    implementation(libs.coroutines.core)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.sqldelight.sqlite.driver)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
}
