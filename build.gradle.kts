// SPDX-License-Identifier: GPL-3.0-or-later
import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.DetektCreateBaselineTask
import io.gitlab.arturbosch.detekt.extensions.DetektExtension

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

// detekt skips baseline entries that no longer match, so a fixed finding could come back unseen
// and the baseline could only grow. Each baseline must still match every entry, and stay within
// its count here, which only goes down.
val detektBaselineLimits = mapOf(":" to 0, ":engine:core" to 20)

allprojects {
    pluginManager.withPlugin("io.gitlab.arturbosch.detekt") {
        tasks.withType<Detekt>().configureEach { exclude("**/*.g.kt") }
        tasks.withType<DetektCreateBaselineTask>().configureEach { exclude("**/*.g.kt") }
        // Read late: a module's own script sets its baseline after this block runs.
        val committed = provider { extensions.getByType<DetektExtension>().baseline!! }
        val limit = detektBaselineLimits.getValue(path)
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
                    val baseline = committed.get()
                    val kept = ids(baseline)
                    // detekt writes no file when nothing is found.
                    val found = fresh.get().asFile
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
