// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library.details

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.common.MemoryPreference
import `in`.onpy.lightview.engine.library.connections.Account
import `in`.onpy.lightview.engine.library.connections.FakeAuth
import `in`.onpy.lightview.engine.noZones
import `in`.onpy.lightview.engine.source.FakeMediaSource
import `in`.onpy.lightview.engine.source.MediaSource
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DetailsStageTest {
    private val h = PipelineHarness()

    private fun stage(covered: Set<String> = emptySet(), others: Map<String, MediaSource> = emptyMap()) =
        DetailsStage(
            h.libraryWork(others),
            MetadataProcessor(h.catalog.db, h.kept, h.choices.marks, noZones, h.clock),
            object : OtherDevices {
                override fun covered() = covered

                override suspend fun freshen() = Unit
            },
            Account(FakeAuth("token"), {}, h.catalog.db, h.clock, MemoryPreference(WorkPreferences())) {},
            changed = {},
        )

    private fun unread(sourceId: Long = h.catalog.sourceId) =
        h.catalog.db.assetMetadataQueries
            .pending(sourceId, h.clock.millis(), 10)
            .executeAsList()
            .map { it.name }

    @Test
    fun `a file another device's index covers is left out of what is pending, and not read`() =
        runTest {
            h.source.put("covered.jpg")
            h.source.put("other.jpg")
            h.list()
            val stage = stage(covered = setOf(h.contentKey("covered.jpg")))

            assertEquals(Pipeline.Pending(1), stage.pending())
            stage.slice { true }

            assertEquals(listOf("covered.jpg"), unread())
        }

    @Test
    fun `a folder whose sign-in expired leaves the next one read, and the slice says why`() =
        runTest {
            val second = FakeMediaSource()
            val secondId = h.catalog.addFolder("second")
            h.source.put("a.jpg")
            second.put("b.jpg")
            h.list()
            h.list(second, secondId)
            h.source.failingReads["a.jpg"] = SourceError.AuthExpired

            val slice = stage(others = mapOf("second" to second)).slice { true }

            assertEquals(Pipeline.Slice.Problem(passes = false, "details: AuthExpired"), slice)
            assertEquals(emptyList(), unread(secondId))
        }
}
