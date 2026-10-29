// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.scan

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.TestCatalog
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/** Wherever the kills land, the catalog must end as an unkilled walk leaves it. */
class WalkKillTest {
    /** Each file's asset after the walks: its first walk's id (or "new"), revision and whether it is missing. */
    private data class Entry(val asset: String, val revision: Long, val missing: Boolean)

    private val folders = listOf("2023", "2024/a", "2024/b", "2025", "videos")

    /** Sixty files, so a few deletions stay under the sweep guard's limits. */
    private fun library(source: FakeMediaSource) {
        for (folder in folders) repeat(12) { source.put("$folder/IMG_$it.jpg") }
    }

    private fun change(source: FakeMediaSource) {
        source.put("2025/IMG_new1.jpg")
        source.put("2023/IMG_new2.jpg")
        source.put("2024/a/IMG_3.jpg", size = 2_000)
        source.move("videos/IMG_5.jpg", "2023/IMG_moved_up.jpg")
        source.move("2023/IMG_7.jpg", "2025/IMG_moved_down.jpg")
        source.remove("2024/b/IMG_1.jpg")
        source.remove("2025/IMG_9.jpg")
    }

    private val locators =
        folders.flatMap { folder -> (0 until 12).map { "$folder/IMG_$it.jpg" } } +
            listOf(
                "2025/IMG_new1.jpg",
                "2023/IMG_new2.jpg",
                "2023/IMG_moved_up.jpg",
                "2025/IMG_moved_down.jpg",
            )

    private suspend fun run(killEvery: Int?): Pair<Map<String, Entry?>, Int> {
        val catalog = TestCatalog()
        val source = FakeMediaSource()
        library(source)
        Scanner(catalog.db).scan(catalog.sourceId, source)
        val firstIds =
            locators
                .associateWith { catalog.assetAt(it)?.id }
                .values
                .filterNotNull()
                .toSet()

        change(source)
        val before = source.steps
        var restarts = 0
        while (true) {
            source.killAfter = killEvery
            try {
                // A fresh scanner, as after a restart: only what was committed survives.
                val report = Scanner(catalog.db).scan(catalog.sourceId, source)
                if (report.status == ScanStatus.Complete) break
            } catch (_: FakeMediaSource.SimulatedCrash) {
                if (++restarts > 200) fail("killed every $killEvery steps, the walk never completed")
            }
        }
        val entries =
            locators.associateWith { locator ->
                catalog.assetAt(locator)?.let {
                    Entry(if (it.id in firstIds) it.id else "new", it.revision, it.missing_since != null)
                }
            }
        return entries to source.steps - before
    }

    @Test
    fun `a walk killed at any step ends as an unkilled walk`() =
        runTest {
            val (reference, steps) = run(killEvery = null)

            // Asset ids are random per catalog, so ids from the first walk compare by position.
            fun normalized(entries: Map<String, Entry?>) =
                entries.mapValues { (_, e) -> e?.copy(asset = if (e.asset == "new") "new" else "first") }

            for (every in 1..steps) {
                val (killed, _) = run(killEvery = every)
                assertEquals(normalized(reference), normalized(killed), "killed every $every steps")
            }
        }
}
