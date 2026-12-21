// SPDX-License-Identifier: GPL-3.0-or-later
import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.DetektCreateBaselineTask
import io.gitlab.arturbosch.detekt.extensions.DetektExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.sqldelight) apply false
    alias(libs.plugins.spotless)
    alias(libs.plugins.detekt)
}

// Design limits (parameter counts, class and interface size, injected dispatchers) and unused
// declarations: the rest of the style is ktlint's, through Spotless. The core runs its own analysis,
// with types resolved.
detekt {
    buildUponDefaultConfig = false
    config.setFrom("config/detekt/detekt.yml")
    baseline = file("config/detekt/baseline.xml")
    source.setFrom(
        "engine/ml/src/main/kotlin",
        "engine/android/src/main/kotlin",
        "app/android/app/src/main/kotlin",
    )
}

// The engine's plain JVM modules share one setup; each module's own script adds its libraries.
subprojects {
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        // Fakes and fixture media, shared by the module's tests and, through testFixtures(project(…)), by other
        // modules' tests.
        pluginManager.apply("java-test-fixtures")
        pluginManager.apply("io.gitlab.arturbosch.detekt")

        extensions.configure<KotlinJvmProjectExtension> {
            jvmToolchain(17)
            compilerOptions {
                moduleName.set("lightview" + path.replace(':', '-'))
                // The engine's own JVM modules may use what is public only for them; the Android side and the
                // hosts may not.
                optIn.add("in.onpy.lightview.engine.common.EngineInternal")
            }
        }

        // Only a plain JVM module's analysis can resolve types, which InjectDispatcher needs.
        extensions.configure<DetektExtension> {
            buildUponDefaultConfig = false
            config.setFrom(rootProject.file("config/detekt/detekt.yml"))
            rootProject
                .file("config/detekt/${path.removePrefix(":engine:").replace(':', '-')}-baseline.xml")
                .takeIf { it.isFile }
                ?.let { baseline = it }
            source.setFrom("src/main/kotlin")
        }
        val main = extensions.getByType<SourceSetContainer>().named("main")
        tasks.withType<Detekt>().configureEach {
            classpath.setFrom(main.map { it.compileClasspath + it.output.classesDirs })
            jvmTarget = "17"
        }
        tasks.withType<DetektCreateBaselineTask>().configureEach {
            classpath.setFrom(main.map { it.compileClasspath + it.output.classesDirs })
            jvmTarget = "17"
        }

        dependencies {
            "testImplementation"(kotlin("test"))
            "testImplementation"(platform(libs.junit.bom))
            "testImplementation"(libs.junit.jupiter)
            "testImplementation"(libs.coroutines.test)
            "testRuntimeOnly"(libs.junit.launcher)
        }

        tasks.named<Test>("test") {
            useJUnitPlatform()
            // A test JUnit can't run (one returning a value, say) fails the build instead of being dropped.
            systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
            // Fixture-based tests read .cache/fixtures and skip themselves when it is absent.
            systemProperty("lightview.fixtures", rootProject.file(".cache/fixtures").absolutePath)
            val groundTruth = rootProject.file(".cache/fixtures/ground-truth.json")
            inputs.file(groundTruth).optional().withPropertyName("groundTruth")
            // rclone crypt's cases, kept as files rather than resources.
            systemProperty("lightview.crypt", rootProject.file("engine/source/src/test/crypt").absolutePath)
            inputs.dir(rootProject.file("engine/source/src/test/crypt")).withPropertyName("cryptCases")
            // The bundled place table, so fixture dates get time zones from their positions.
            systemProperty(
                "lightview.places",
                rootProject.file("engine/android/src/main/assets/places.tsv.gzip").absolutePath,
            )
        }
    }
}

// detekt skips baseline entries that no longer match, so a fixed finding could come back unseen
// and the baseline could only grow. Each baseline must still match every entry, and stay within
// its count here, which only goes down. A module with no baseline file is held at no findings.
val detektBaselineLimits = mapOf(":engine:source" to 1, ":engine:core" to 19)

allprojects {
    pluginManager.withPlugin("io.gitlab.arturbosch.detekt") {
        tasks.withType<Detekt>().configureEach { exclude("**/*.g.kt") }
        tasks.withType<DetektCreateBaselineTask>().configureEach { exclude("**/*.g.kt") }
        // Read late: a module's own script may set its baseline after this block runs.
        val committed =
            provider { listOfNotNull(extensions.getByType<DetektExtension>().baseline?.takeIf { it.isFile }) }
        val limit = detektBaselineLimits.getOrDefault(path, 0)
        val fresh = layout.buildDirectory.file("detekt/current-findings.xml")
        val findings =
            tasks.register<DetektCreateBaselineTask>("detektCurrentFindings") {
                val detekt = tasks.named<Detekt>("detekt").get()
                setSource(detekt.source)
                config.setFrom(detekt.config)
                buildUponDefaultConfig.set(false)
                baseline.set(fresh)
                // An existing file would be merged into, not replaced.
                doFirst { fresh.get().asFile.delete() }
            }
        val guard =
            tasks.register("detektBaselineCheck") {
                dependsOn(findings)
                inputs.files(committed, fresh)
                doLast {
                    fun ids(file: File) =
                        Regex("<ID>(.*?)</ID>").findAll(file.readText()).map { it.groupValues[1] }.toSet()
                    // detekt writes no file when nothing is found.
                    val found = fresh.get().asFile
                    // A module with no file has no entries: detekt itself fails on any finding.
                    for (baseline in committed.get()) {
                        val kept = ids(baseline)
                        val stale = kept - if (found.isFile) ids(found) else emptySet()
                        if (stale.isNotEmpty()) {
                            throw GradleException(
                                "${baseline.name} has entries that no longer match a finding, so run " +
                                    "./gradlew detektBaseline and lower its limit:\n" + stale.joinToString("\n"),
                            )
                        }
                        if (kept.size > limit) {
                            throw GradleException(
                                "${baseline.name} has ${kept.size} entries, more than its limit of $limit",
                            )
                        }
                    }
                }
            }
        tasks.named("detekt") { finalizedBy(guard) }
    }
}

spotless {
    kotlin {
        target("engine/**/src/**/*.kt", "app/android/app/src/**/*.kt")
        targetExclude("**/*.g.kt", "**/build/**")
        // Packages are in.onpy.lightview, and `in` is a Kotlin keyword written in
        // backticks, which ktlint's package-name rule rejects.
        ktlint(libs.versions.ktlint.get()).editorConfigOverride(
            mapOf(
                "ktlint_standard_package-name" to "disabled",
                // Off by default in ktlint 1.8; without it, unused imports pile up unnoticed.
                "ktlint_standard_no-unused-imports" to "enabled",
            ),
        )
        licenseHeader("// SPDX-License-Identifier: GPL-3.0-or-later\n")
    }
    kotlinGradle {
        target("*.gradle.kts", "engine/**/*.gradle.kts", "app/android/**/*.gradle.kts")
        targetExclude("**/build/**")
        ktlint(libs.versions.ktlint.get()).editorConfigOverride(mapOf("ktlint_standard_no-unused-imports" to "enabled"))
    }
}
