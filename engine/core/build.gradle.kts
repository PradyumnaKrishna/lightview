// SPDX-License-Identifier: GPL-3.0-or-later
import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.DetektCreateBaselineTask

// Platform-independent engine: source contract, catalog, scanner, download budget.
// Plain JVM so it is tested on the development machine; Android-specific pieces
// (WorkManager, decoders, the Keystore) live in a separate module that depends on it.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.sqldelight)
    // Fakes, fixture media and the pipeline harness, shared by this module's tests and,
    // through testFixtures(project(":engine:core")), by the Android engine's.
    `java-test-fixtures`
    alias(libs.plugins.detekt)
}

// The core alone is plain JVM, so only its analysis can resolve types, which InjectDispatcher needs.
detekt {
    buildUponDefaultConfig = false
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    baseline = rootProject.file("config/detekt/core-baseline.xml")
    source.setFrom("src/main/kotlin")
}

tasks.withType<Detekt>().configureEach {
    classpath.setFrom(sourceSets.main.map { it.compileClasspath + it.output.classesDirs })
    jvmTarget = "17"
}

tasks.withType<DetektCreateBaselineTask>().configureEach {
    classpath.setFrom(sourceSets.main.map { it.compileClasspath + it.output.classesDirs })
    jvmTarget = "17"
}

kotlin {
    jvmToolchain(17)
}

sqldelight {
    databases {
        create("CatalogDatabase") {
            packageName.set("in.onpy.lightview.engine.catalog.db")
            srcDirs("src/main/sqldelight")
            // Migrations from 1.sqm on, each snapshot verified; a file at or below
            // SquashedSchema.CATALOG_SQUASHED is replaced at open, so squashing them back into
            // the .sq files means deleting them and their snapshots and raising it past them.
            schemaOutputDirectory.set(file("src/main/sqldelight/databases"))
            verifyMigrations.set(true)
            // minSdk 31 ships SQLite 3.32; the 3.24 dialect is a safe floor (no DROP COLUMN, 3.35).
            dialect(libs.sqldelight.dialect.sqlite324)
        }
        // Kept stores live in their own file: the catalog is rebuildable, these are not.
        create("KeptDatabase") {
            packageName.set("in.onpy.lightview.engine.kept.db")
            srcDirs("src/main/sqldelight-kept")
            // Never rebuilt, so every migration keeps what still has a use, each snapshot verified.
            schemaOutputDirectory.set(file("src/main/sqldelight-kept/databases"))
            verifyMigrations.set(true)
            dialect(libs.sqldelight.dialect.sqlite324)
        }
        // What the user chose: never rebuilt, so it lives apart from the catalog.
        create("UserDatabase") {
            packageName.set("in.onpy.lightview.engine.user.db")
            srcDirs("src/main/sqldelight-user")
            // Never rebuilt, so every migration keeps every row, each snapshot verified.
            schemaOutputDirectory.set(file("src/main/sqldelight-user/databases"))
            verifyMigrations.set(true)
            dialect(libs.sqldelight.dialect.sqlite324)
        }
        // What the Analysis stage found in photos: rebuildable from kept previews, but hours
        // of work on a phone, so it lives apart from the catalog and outlives its rebuilds.
        create("DerivedDatabase") {
            packageName.set("in.onpy.lightview.engine.derived.db")
            srcDirs("src/main/sqldelight-derived")
            // A file at or below SquashedSchema.SQUASHED is replaced at open; later ones migrate.
            schemaOutputDirectory.set(file("src/main/sqldelight-derived/databases"))
            verifyMigrations.set(true)
            dialect(libs.sqldelight.dialect.sqlite324)
        }
    }
}

dependencies {
    implementation(libs.coroutines.core)
    implementation(libs.sqldelight.coroutines)
    implementation(libs.metadata.extractor)
    implementation(libs.bouncycastle)
    implementation(libs.okhttp)
    // Export files are JSON; Android ships org.json, so only tests need the library itself.
    compileOnly(libs.org.json)

    testFixturesImplementation(libs.coroutines.core)
    testFixturesImplementation(libs.sqldelight.sqlite.driver)
    testFixturesImplementation(libs.org.json)

    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.sqldelight.sqlite.driver)
    testImplementation(libs.org.json)
    testImplementation(libs.konsist)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    // A test JUnit can't run (one returning a value, say) fails the build instead of being dropped.
    systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
    // Fixture-based tests read .cache/fixtures and skip themselves when it is absent.
    systemProperty("lightview.fixtures", rootProject.file(".cache/fixtures").absolutePath)
    // The bundled place table, so fixture dates get time zones from their positions.
    systemProperty("lightview.places", rootProject.file("engine/android/src/main/assets/places.tsv.gzip").absolutePath)
    inputs.file(rootProject.file(".cache/fixtures/ground-truth.json")).optional().withPropertyName("groundTruth")
    // The simulation tests run 20 seeds each; -Pseeds=200 runs more.
    providers.gradleProperty("seeds").orNull?.let { systemProperty("lightview.seeds", it) }
    // SyncArchitectureTest reads the Android engine's sources too.
    inputs.dir(rootProject.file("engine/android/src/main/kotlin")).withPropertyName("androidSources")
}

// The fake Drive for the app on the emulator: ./gradlew :engine:core:runFakeDrive --args="<folder> [port]"
tasks.register<JavaExec>("runFakeDrive") {
    classpath = sourceSets["testFixtures"].runtimeClasspath
    mainClass.set("in.onpy.lightview.engine.source.drive.FakeDriveMainKt")
}
