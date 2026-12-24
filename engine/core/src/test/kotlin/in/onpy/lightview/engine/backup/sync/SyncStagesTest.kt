// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.MemoryIntentSecrets
import `in`.onpy.lightview.engine.MemorySecret
import `in`.onpy.lightview.engine.MemoryUnlockedSecret
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.SilentNotices
import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.backup.file.syncItems
import `in`.onpy.lightview.engine.backup.keys.BackupKeys
import `in`.onpy.lightview.engine.backup.keys.Passphrase
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.format.FileKind
import `in`.onpy.lightview.engine.backup.sync.space.AppData
import `in`.onpy.lightview.engine.backup.sync.space.DriveFull
import `in`.onpy.lightview.engine.backup.sync.space.FakeAppData
import `in`.onpy.lightview.engine.backup.sync.state.Intents
import `in`.onpy.lightview.engine.backup.sync.state.Membership
import `in`.onpy.lightview.engine.backup.sync.state.SyncStore
import `in`.onpy.lightview.engine.common.MemoryPreference
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.work.FakeWorkRequests
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.PipelineRequests
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
import `in`.onpy.lightview.engine.work.budget.DownloadBudget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SyncStagesTest {
    private val drive = Unreliable(FakeAppData())
    private val clock = MutableClock()
    private val passphrase = Passphrase.random()
    private val key = fakeDerive(passphrase, ByteArray(16))
    private val scope = CoroutineScope(Job())

    @AfterTest
    fun cancel() = scope.cancel()

    /** Sync as the engine builds it, over a phone of its own. */
    private inner class Phone(name: String) {
        val library = PipelineHarness(clock = clock)
        val store = SyncStore(library.user)
        val syncKey = MemorySecret()
        val requests = PipelineRequests(File(Files.createTempDirectory("sync").toFile(), "pipeline.json"))
        val intents = Intents(library.user, MemoryIntentSecrets(), clock)
        private val backupKeys = BackupKeys(MemorySecret(), MemoryUnlockedSecret()).also { it.adopt(passphrase, key) }
        private val joined = JoinedLibrary(syncKey, backupKeys)
        private val engines =
            SyncEngines(
                drive,
                library.choices,
                store,
                syncItems(library, library.choices),
                DownloadBudget(library.catalog.db, null, clock),
                { DeviceInfo(name, name, "test") },
                clock,
            )
        private val state = SyncState(store, joined, backupKeys, SilentNotices, { true }, { Long.MIN_VALUE })
        private val sync =
            Sync(
                SyncShared(store, joined, state, engines, requests, FakeWorkRequests(), clock),
                intents,
                backupKeys,
                MemoryPreference(BackupLevel.Details),
                { Long.MIN_VALUE },
                scope,
            )
        val control = sync.control
        val keys = sync.stages.first { it.id == StageId.Keys }
        val choices = sync.stages.first { it.id == StageId.Choices }
        val upload = sync.stages.first { it.id == StageId.Upload }
        val copy = sync.stages.first { it.id == StageId.Copy }
        val others = sync.others

        fun leaving() = sync.leaving()

        suspend fun turnOn(): Pipeline.Slice {
            control.turnOn(null)
            return keys.slice { true }
        }

        fun opsBatches(): Int {
            val dataKey = Membership.decode(syncKey.load()!!).key
            return drive.list().count { dataKey.kindOf(it) == FileKind.Ops }
        }
    }

    @Test
    fun `a Drive out of reach or full ends each stage's slice with its problem`() =
        runTest {
            val phone = Phone("phone")
            phone.turnOn()
            phone.library.indexed("a.jpg")
            val failures =
                listOf(
                    SourceException(SourceError.Offline, "offline") to Pipeline.Slice.Problem(true, "sync: Offline"),
                    DriveFull() to Pipeline.Slice.Problem(false, "sync: DriveFull"),
                )

            for ((failure, problem) in failures) {
                drive.failure = failure
                for (stage in listOf(phone.keys, phone.choices, phone.copy, phone.upload)) {
                    assertEquals(problem, stage.slice { true }, "${stage.id} under $failure")
                }
            }
        }

    @Test
    fun `turning on with no library in Drive starts one`() =
        runTest {
            val phone = Phone("phone")

            assertEquals(Pipeline.Slice.Done, phone.turnOn())
            assertEquals(TurnOn.Done(created = true), phone.control.turnOnOutcome())
        }

    @Test
    fun `turning on while Drive is out of reach waits, and one that won't pass fails`() =
        runTest {
            drive.failure = SourceException(SourceError.Offline, "offline")
            val phone = Phone("phone")
            phone.turnOn()
            assertEquals(TurnOn.Waiting(Wait.Offline), phone.control.turnOnOutcome())

            drive.failure = SourceException(SourceError.AuthExpired, "expired")
            val tablet = Phone("tablet")
            tablet.turnOn()
            assertEquals(TurnOn.Failed(SourceError.AuthExpired), tablet.control.turnOnOutcome())
        }

    @Test
    fun `sync starts though the membership it keeps can't be read`() =
        runTest {
            val phone = Phone("phone")
            phone.syncKey.save("not a membership")

            phone.control.start()
        }

    @Test
    fun `a choice is pushed by the Choices slice, which answers the ask`() =
        runTest {
            val phone = Phone("phone")
            phone.turnOn()
            val batches = phone.opsBatches()
            phone.library.choices.marks
                .mark(setOf(Fingerprint("a".repeat(64))), Mark.Favorite, on = true)

            phone.choices.slice { true }

            assertEquals(batches + 1, phone.opsBatches())
            assertNull(phone.requests.get().choicesAt)
        }

    @Test
    fun `details another device packed are covered once the Choices slice reads its index`() =
        runTest {
            val tablet = Phone("tablet")
            tablet.turnOn()
            tablet.library.indexed("a.jpg")
            tablet.choices.slice { true }
            tablet.upload.slice { true }
            val phone = Phone("phone")
            phone.turnOn()

            phone.choices.slice { true }

            assertEquals(setOf(tablet.library.contentKey("a.jpg")), phone.others.covered())
        }

    @Test
    fun `switching off forgets the membership, the intents and the ask`() =
        runTest {
            val phone = Phone("phone")
            phone.turnOn()
            phone.intents.turnOn(null)
            assertNotNull(phone.choices.pending())

            phone.control.turnOff()

            assertNull(phone.choices.pending())
            assertEquals(emptyList(), phone.intents.states())
            assertNull(phone.requests.get().choicesAt)
        }

    @Test
    fun `while the keys are due, nothing waits to be uploaded or copied`() =
        runTest {
            val phone = Phone("phone")
            phone.turnOn()
            phone.library.indexed("a.jpg")
            phone.choices.slice { true }
            assertNotNull(phone.upload.pending())
            assertNotNull(phone.copy.pending())

            phone.store.keysDue = true

            assertNull(phone.upload.pending())
            assertNull(phone.copy.pending())
        }

    @Test
    fun `a change waiting for more is due once the user leaves the app`() =
        runTest {
            val phone = Phone("phone")
            phone.turnOn()
            phone.choices.slice { true }
            phone.requests.update { it.copy(choicesAt = clock.instant().plusSeconds(30)) }
            assertNull(phone.choices.pending())

            phone.leaving()

            assertNotNull(phone.choices.pending())
        }

    @Test
    fun `freshening returns when Drive doesn't answer, and its ask stays`() =
        runTest {
            val phone = Phone("phone")
            phone.turnOn()
            phone.choices.slice { true }
            clock.advance(PackView.FRESH.plus(Duration.ofMinutes(1)))
            drive.failure = SourceException(SourceError.Offline, "offline")

            phone.others.freshen()

            assertEquals(clock.instant(), phone.requests.get().choicesAt)
        }
}

/** Drive as [drive] until [failure] is set; then each listing and write throws it. */
private class Unreliable(private val drive: AppData) : AppData by drive {
    var failure: Exception? = null

    private fun <T> answer(call: () -> T): T = failure?.let { throw it } ?: call()

    override fun list(prefix: String) = answer { drive.list(prefix) }

    override fun startToken() = answer { drive.startToken() }

    override fun changes(token: String) = answer { drive.changes(token) }

    override fun create(name: String, bytes: ByteArray, properties: Map<String, String>, sent: (bytes: Long) -> Unit) =
        answer { drive.create(name, bytes, properties, sent) }

    override fun create(name: String, content: File, properties: Map<String, String>, sent: (bytes: Long) -> Unit) =
        answer { drive.create(name, content, properties, sent) }
}
