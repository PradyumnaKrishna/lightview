// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import com.lemonappdev.konsist.api.Konsist
import `in`.onpy.lightview.engine.models.ModelCatalog
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceFile
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The cloud library is only ever read. The one exception is `backup/sync/`, which creates and lists
 * files only in Drive's hidden app-data folder; the model fetcher only GETs pinned model files, and
 * sign-in only posts to Google's token endpoint.
 */
class ReadOnlyArchitectureTest {
    private val root = File("../..").canonicalFile

    @Test
    fun `the source contracts can only read`() {
        assertEquals(setOf("getRoot", "list", "open", "probe"), methodsOf(MediaSource::class.java))
        assertEquals(setOf("getSize", "getBytesReceived", "read", "close"), methodsOf(SourceFile::class.java))
    }

    private fun methodsOf(type: Class<*>) =
        type.methods
            .filterNot {
                it.isSynthetic
            }.map { it.name.removeSuffix("\$default") }
            .toSet()

    @Test
    fun `nothing that reaches the user's media calls a write`() {
        val files =
            Sources.kotlin(
                "engine/source/src/main/kotlin",
                "engine/android/src/main/kotlin/in/onpy/lightview/engine/android/phone/PhoneMediaStore.kt",
            )
        val writes =
            Regex(
                // A request body (every OkHttp write but DELETE needs one), DELETE, a method by
                // name, file write modes, and the media store's own writes and write requests but
                // its trash and delete requests, which the next test pins.
                """openOutputStream|requestMethod|RequestBody|create(?!(?:Trash|Delete)Request)\w*Request|""" +
                    """\.(post|patch|delete|method|insert|update|applyBatch)\(|"w[ta]?"|"rw[t]?"""",
            )
        val found =
            files
                .flatMap { file ->
                    writes.findAll(file.readText()).map { "${file.relativeTo(root)}: ${it.value}" }
                }

        assertTrue(files.size >= 8, "scanned only ${files.size} files")
        assertEquals(emptyList(), found)
    }

    @Test
    fun `the phone's media is trashed, restored and deleted only through android's requests, which ask the user`() {
        val code =
            listOf("engine", "app/android")
                .flatMap {
                    root
                        .resolve(it)
                        .walk()
                        .filter { f ->
                            f.extension == "kt" && "/build/" !in f.path
                        }.toList()
                }.filter { "/test/" !in it.path && "/androidTest/" !in it.path }
        val asks = Regex("""MediaStore\.create\w+Request""")
        val calls = code.flatMap { file -> asks.findAll(file.readText()).map { "${file.name}: ${it.value}" } }

        assertEquals(
            setOf(
                "PhoneMediaStore.kt: MediaStore.createTrashRequest",
                "PhoneMediaStore.kt: MediaStore.createDeleteRequest",
            ),
            calls.toSet(),
        )
    }

    @Test
    fun `only the scan hides files or deletes one, and the feed does neither`() {
        val hides = Regex("""markMissing\(|markMissingById\(|markTrashed\(|sourceObjectQueries\.delete\(""")
        val outside =
            listOf("engine", "app/android")
                .flatMap { root.resolve(it).walk().filter { f -> f.extension == "kt" && "/src/main/" in f.path } }
                .filterNot { "/library/scan/" in it.path }
                .flatMap { file -> hides.findAll(file.readText()).map { "${file.name}: ${it.value}" } }
        val feed = Konsist.scopeFromProduction("engine/core").classes().single { it.name == "Feed" }

        assertEquals(emptyList(), outside)
        assertEquals(emptyList(), hides.findAll(feed.text).map { it.value }.toList())
    }

    // Structural, like the scan's: a guard on where rule 4's deletions live, not on what they do.
    @Test
    fun `only tidy, and the kept store itself, lets kept data or gone files' rows go`() {
        val lets =
            Regex(
                """sourceObjectQueries\.deleteAll\(|forgetPreviewState\(|cleanArchived\(|forgetArchived\(|""" +
                    """\.forget\((?:[^()]|\([^()]*\))*::master""",
            )
        val outside =
            listOf("engine", "app/android")
                .flatMap { root.resolve(it).walk().filter { f -> f.extension == "kt" && "/src/main/" in f.path } }
                .filterNot { "/library/tidy/" in it.path || "/data/kept/" in it.path }
                .flatMap { file -> lets.findAll(file.readText()).map { "${file.name}: ${it.value}" } }

        assertEquals(emptyList(), outside)
    }

    @Test
    fun `sync writes only to the app data folder`() {
        val sync =
            Sources
                .kotlin("engine/core/src/main/kotlin/in/onpy/lightview/engine/backup/sync")
                .joinToString("\n") { it.readText() }
        // Every query that lists files or changes; uploads name their parent instead.
        val listings =
            Regex(""""(\${'$'}api/)?(files\?|changes[?/])[^"\n]*"""")
                .findAll(sync)
                .map { it.value }
                .filterNot { "uploadType" in it }
                .toList()

        assertTrue(listings.size >= 3, "found only $listings")
        assertTrue(listings.all { "spaces=\$SPACE" in it }, "a listing outside app data: $listings")
        assertEquals(1, Regex("""put\("parents"""").findAll(sync).count())
        assertTrue("""put("parents", JSONArray().put(SPACE))""" in sync, "files are created outside app data")
        assertTrue("""const val SPACE = "appDataFolder"""" in sync)
    }

    @Test
    fun `sign-in posts only to google's token endpoint`() {
        val code =
            Sources
                .kotlin("engine/core/src/main/kotlin/in/onpy/lightview/engine/library/connections")
                .joinToString("\n") { it.readText() }

        assertEquals(1, Regex("""\.post\(|RequestBody""").findAll(code).count())
        // The one request with a body, whatever the formatter does to its lines.
        val tokenRequest = Regex("""Request\s*\.Builder\(\)[\s.]*url\(tokenEndpoint\)[\s.]*post\(form\)""")
        assertEquals(1, tokenRequest.findAll(code).count(), "a post that isn't the token request")
        assertTrue("""const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"""" in code)
    }

    @Test
    fun `models come only from their publishers' pinned hosts, by GET`() {
        val code =
            Sources
                .kotlin(
                    "engine/models/src/main/kotlin",
                    "engine/core/src/main/kotlin/in/onpy/lightview/engine/smart",
                ).joinToString("\n") { it.readText() }
        // Local files are written and deleted on the phone; only HTTP requests matter here.
        val writes = Regex("""RequestBody|\.(post|patch|method)\(""")

        assertEquals(emptyList(), writes.findAll(code).map { it.value }.toList())
        // The one request the fetcher builds, a GET, whatever the formatter does to its lines.
        val requests = Regex("""Request\s*\.Builder\(\)[\s.]*url\(url\)[\s.]*get\(\)""")
        assertEquals(1, Regex("""Request\s*\.Builder\(\)""").findAll(code).count())
        assertEquals(1, requests.findAll(code).count(), "the one request must be a GET")
        assertTrue("""chain.request().method != "GET"""" in code, "the fetcher must refuse anything but GET")
        val urls =
            ModelCatalog.RELEASE.packs.flatMap { pack -> pack.downloads.flatMap { it.urls } } +
                ModelCatalog.REGISTRY_URL
        assertTrue(
            urls.all { url ->
                val host = java.net.URI(url).host
                url.startsWith("https://") && ModelCatalog.HOSTS.any { host == it || host.endsWith(".$it") }
            },
            "a model URL off the pinned hosts: $urls",
        )
    }
}
