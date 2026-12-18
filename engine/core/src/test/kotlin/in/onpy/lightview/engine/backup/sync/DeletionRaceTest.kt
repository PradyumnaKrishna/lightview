// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.FakeMediaSource
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.backup.file.LibraryBackup
import `in`.onpy.lightview.engine.backup.sync.crypto.DataKey
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import kotlinx.coroutines.test.runTest
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A device that read Drive's changes just before the library was deleted leaves nothing
 * behind: what it writes after the deleter's last listing is taken back, and it stops.
 */
class DeletionRaceTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()

    @Test
    fun `packs, a copy and the entry written after the library was deleted don't stay`() =
        runTest {
            val library = PipelineHarness(source = FakeMediaSource(), clock = clock)
            val user = library.catalog.userData(library.user)
            val store = SyncStore(library.user)
            val key = DataKey.random()
            val budget = DownloadBudget(library.catalog.db, { Long.MAX_VALUE }, Today(clock))
            val backup =
                LibraryBackup(library.catalog.db, library.kept, user, library.files, clock, library.store::forget)
            val device = DeviceInfo("tablet", "tablet", "test")
            library.indexed("a.jpg")
            ChoiceSync(drive, key, user, store, device, clock).run()
            Deletion.write(drive, key.libraryId, "phone", clock.instant())
            Deletion.deleteAll(drive) { true }

            ContentSync(drive, key, store, backup, budget, clock).upload(BackupLevel.Details)
            CopySync(drive, key, user, store, backup, budget, device, clock).commit(BackupLevel.Details)

            assertEquals(listOf(Deletion.PREFIX + key.libraryId), drive.list().map { it.name })
            assertEquals(SyncProblem.LibraryDeleted("phone"), store.stop)
        }

    @Test
    fun `a batch and entry published as the library was deleted go at the next run`() {
        val tablet = TestSyncDevice("tablet", drive, clock, recoveryKey())
        tablet.turnOn()
        tablet.choices()
        val libraryId = tablet.membership!!.key.libraryId
        // Another device deletes the library right after this one read the changes.
        val deletedAfterReading =
            object : AppData by drive {
                override fun changes(token: String) =
                    drive.changes(token).also {
                        Deletion.write(drive, libraryId, "phone", clock.instant())
                        Deletion.deleteAll(drive) { true }
                    }
            }
        tablet.user.mark(setOf(Fingerprint("a".repeat(64))), Mark.Favorite, on = true)
        clock.advance(Duration.ofDays(2))

        val m = tablet.membership!!
        ChoiceSync(
            deletedAfterReading,
            m.key,
            tablet.user,
            tablet.store,
            tablet.info,
            clock,
            m.signer,
            tablet.keys.roster(m),
            m.head,
        ).run()
        tablet.choices()

        assertEquals(listOf(Deletion.PREFIX + libraryId), drive.list().map { it.name })
        assertEquals(SyncProblem.LibraryDeleted("phone"), tablet.store.stop)
    }
}
