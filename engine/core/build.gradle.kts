// SPDX-License-Identifier: GPL-3.0-or-later

// Platform-independent engine: source contract, catalog, scanner, download budget.
// Plain JVM so it is tested on the development machine; Android-specific pieces
// (JobScheduler, decoders, the Keystore) live in a separate module that depends on it.
// The root build adds what every JVM module shares: test fixtures, detekt with types, JUnit.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.sqldelight)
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
    // Core's own surface hands out their types: the platform's ports, the connections, the models.
    api(project(":engine:common"))
    api(project(":engine:source"))
    api(project(":engine:media"))
    api(project(":engine:models"))
    implementation(libs.coroutines.core)
    implementation(libs.sqldelight.coroutines)
    implementation(libs.metadata.extractor)
    implementation(libs.bouncycastle)
    implementation(libs.okhttp)
    // Export files are JSON; Android ships org.json, so only tests need the library itself.
    compileOnly(libs.org.json)

    testFixturesApi(testFixtures(project(":engine:common")))
    testFixturesApi(testFixtures(project(":engine:source")))
    testFixturesApi(testFixtures(project(":engine:media")))
    testFixturesApi(testFixtures(project(":engine:models")))
    testFixturesImplementation(libs.coroutines.core)
    testFixturesImplementation(libs.sqldelight.sqlite.driver)
    testFixturesImplementation(libs.org.json)

    testImplementation(libs.sqldelight.sqlite.driver)
    testImplementation(libs.org.json)
    testImplementation(libs.konsist)
}

tasks.test {
    // The simulation tests run 20 seeds each; -Pseeds=200 runs more.
    providers.gradleProperty("seeds").orNull?.let { systemProperty("lightview.seeds", it) }
    // The architecture tests read every module's sources, the host's and the build files by path.
    val scanned =
        rootProject.fileTree(".") {
            include("*.gradle.kts", "engine/*/build.gradle.kts", "engine/*/src/**/*.kt")
            include("app/android/**/*.kt", "app/android/**/*.kts")
            // The migration tests open the committed snapshots.
            include("engine/core/src/main/sqldelight*/databases/*.db")
            exclude("**/build/**", "**/.*/**")
        }
    inputs
        .files(scanned)
        .withPathSensitivity(PathSensitivity.RELATIVE)
        // Flutter generates folders with none of these files, so checkouts of the same code differ in them.
        .ignoreEmptyDirectories()
        .withPropertyName("scannedSources")
}
