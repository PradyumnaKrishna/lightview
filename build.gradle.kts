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

/**
 * The files tests find through system properties. What they hold decides whether a result can be reused, not
 * where they are, so the build cache serves every checkout.
 */
abstract class TestFiles : CommandLineArgumentProvider {
    /** Fixture-based tests skip themselves without it (tools/fixtures/build.sh). */
    @get:Internal
    abstract val fixtures: DirectoryProperty

    /** What stands for [fixtures] as a whole: ExifTool's reading of every file, and the tokenizer. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val listed: ConfigurableFileCollection

    /** rclone crypt's cases, kept as files rather than resources. */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val crypt: DirectoryProperty

    /** The bundled place table, so fixture dates get time zones from their positions. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val places: RegularFileProperty

    override fun asArguments() =
        listOf(
            "-Dlightview.fixtures=${fixtures.get().asFile}",
            "-Dlightview.crypt=${crypt.get().asFile}",
            "-Dlightview.places=${places.get().asFile}",
        )
}

/** This checkout's fixtures, else those of the checkout a worktree belongs to: a build of them serves both. */
val fixturesFolder: File by lazy {
    val own = file(".cache/fixtures")
    // In a worktree .git is a file: "gitdir: <main checkout>/.git/worktrees/<name>".
    val main =
        file(".git")
            .takeIf { it.isFile }
            ?.readText()
            ?.substringAfter("gitdir:")
            ?.trim()
            ?.let { file(it).resolve("../../../.cache/fixtures").normalize() }
    if (own.isDirectory || main?.isDirectory != true) own else main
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
            // A test JVM ends before C2's optimised code pays back the CPU spent compiling it, unless the
            // simulations are asked for more seeds.
            if (!providers.gradleProperty("seeds").isPresent) jvmArgs("-XX:TieredStopAtLevel=1")
            // A test JUnit can't run (one returning a value, say) fails the build instead of being dropped.
            systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
            jvmArgumentProviders.add(
                objects.newInstance<TestFiles>().apply {
                    fixtures.set(fixturesFolder)
                    listed.from(
                        fixturesFolder.resolve("ground-truth.json"),
                        fixturesFolder.resolve("models/siglip2-tokenizer.model"),
                    )
                    crypt.set(rootProject.file("engine/source/src/test/crypt"))
                    places.set(rootProject.file("engine/android/src/main/assets/places.tsv.gzip"))
                },
            )
        }
    }
}

// Each module is analysed once: a run that lists every finding is compared with the baseline, and detekt
// itself runs after it only to say where a finding the baseline doesn't list is, then fails.
//
// detekt skips baseline entries that no longer match, so a fixed finding could come back unseen
// and the baseline could only grow. Each baseline must still match every entry, and stay within
// its count here, which only goes down. A module with no baseline file is held at no findings.
val detektBaselineLimits = mapOf(":engine:source" to 1, ":engine:core" to 19)

/** The findings a baseline lists; none without a file, which detekt doesn't write when it finds nothing. */
fun findingsIn(baseline: File): Set<String> =
    if (baseline.isFile) {
        Regex("<ID>(.*?)</ID>").findAll(baseline.readText()).map { it.groupValues[1] }.toSet()
    } else {
        emptySet()
    }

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
                    val found = findingsIn(fresh.get().asFile)
                    // A module with no file has no entries: detekt itself fails on any finding.
                    for (baseline in committed.get()) {
                        val kept = findingsIn(baseline)
                        val stale = kept - found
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
        tasks.named("detekt") {
            dependsOn(findings)
            onlyIf("a finding isn't in the baseline") {
                val kept = committed.get().flatMapTo(mutableSetOf(), ::findingsIn)
                (findingsIn(fresh.get().asFile) - kept).isNotEmpty()
            }
            finalizedBy(guard)
        }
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
