// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import `in`.onpy.lightview.engine.backup.sync.TurnOn
import `in`.onpy.lightview.engine.backup.sync.state.IntentKind
import `in`.onpy.lightview.engine.browse.FakeOriginals
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.browse.testBrowse
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.data.db.LocalFiles
import `in`.onpy.lightview.engine.library.LibraryPorts
import `in`.onpy.lightview.engine.library.connections.AccessAlert
import `in`.onpy.lightview.engine.library.connections.AccessNotices
import `in`.onpy.lightview.engine.library.connections.Auth
import `in`.onpy.lightview.engine.library.connections.FakeAuth
import `in`.onpy.lightview.engine.library.folders.AddFolderResult
import `in`.onpy.lightview.engine.library.previews.PreviewScope
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.smart.ModelWants
import `in`.onpy.lightview.engine.smart.SmartPorts
import `in`.onpy.lightview.engine.source.TrashMove
import `in`.onpy.lightview.engine.source.drive.FakeDrive
import `in`.onpy.lightview.engine.system.SystemPorts
import `in`.onpy.lightview.engine.system.health.CheckKind
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.system.settings.FakePrefsStore
import `in`.onpy.lightview.engine.system.settings.Settings
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.engine.work.Lane
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.NowAction
import `in`.onpy.lightview.engine.work.PhoneState
import `in`.onpy.lightview.engine.work.Power
import `in`.onpy.lightview.engine.work.RunOutcome
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.Wait
import `in`.onpy.lightview.engine.work.WorkPorts
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class EngineTest {
    private val clock = MutableClock()

    @Test
    fun `a phone low on space is told once there are photos waiting for it, and told off when there is room`() =
        runBlocking {
            var free = 100_000_000L
            val told = mutableListOf<Boolean>()
            withDriveEngine(
                mapOf("a.jpg" to jpeg()),
                system = { testSystem(it, free = { free }) },
                work = testWork(storage = { synchronized(told) { told += it } }),
            ) { engine, photosId ->
                engine.start()
                engine.lanes.run(Instant.MAX)
                engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)
                withTimeout(5.seconds) {
                    while (synchronized(told) { told.lastOrNull() } !=
                        true
                    ) {
                        delay(10.milliseconds)
                    }
                }

                free = 1_000_000_000L
                engine.lanes.run(Instant.MAX)
                withTimeout(5.seconds) { while (synchronized(told) { told.last() }) delay(10.milliseconds) }
                assertEquals(1, told.count { it })
            }
        }

    @Test
    fun `an engine started low on space never says there is room, which would take the notice down for good`() =
        runBlocking {
            val told = mutableListOf<Boolean>()
            withDriveEngine(
                mapOf("a.jpg" to jpeg()),
                system = { testSystem(it, free = { 100_000_000L }) },
                work = testWork(storage = { synchronized(told) { told += it } }),
            ) { engine, photosId ->
                engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)
                engine.start()
                withTimeout(5.seconds) { while (synchronized(told) { told.isEmpty() }) delay(10.milliseconds) }

                assertEquals(listOf(true), synchronized(told) { told.toList() })
            }
        }

    @Test
    fun `a Drive folder added is listed, read and shown in the timeline`() =
        runBlocking {
            val photos = mapOf("2024/a.jpg" to jpeg(), "2024/b.jpg" to jpeg(), "notes.txt" to "not media".toByteArray())
            withDriveEngine(photos) { engine, photosId ->
                engine.start()

                val added = engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)
                assertIs<AddFolderResult.Added>(added)
                var runs = 0
                while (engine.lanes
                        .run(Instant.MAX)
                        .values
                        .any { it is RunOutcome.More }
                ) {
                    assertTrue(++runs < RUNS, "the lanes still had more after $RUNS runs")
                }

                assertEquals(2, engine.timeline.count(ItemQuery.Timeline))
            }
        }

    @Test
    fun `a background run carries a new file through to its preview`() =
        runBlocking {
            withDriveEngine(mapOf("a.jpg" to jpeg())) { engine, photosId ->
                engine.start()
                engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)

                withTimeout(RUN_WAIT) { engine.lanes.run(Instant.MAX, systemJob = true) }

                val folder = engine.status.folders().single()
                assertEquals(0L to 0L, folder.pendingMetadata to folder.pendingMasters)
                assertEquals(1, engine.timeline.count(ItemQuery.Timeline))
            }
        }

    @Test
    fun `a limit changed during start wins`() =
        runBlocking {
            val cache = RecordingCache()
            withEngine(system = { testSystem(it, browse = testBrowse(originals = cache)) }) { engine ->
                cache.beforeFirst = {
                    runBlocking { engine.settings.update { it.copy(originalCacheBytes = CHANGED) } }
                }

                engine.start()

                assertEquals(CHANGED, withTimeoutOrNull(LIMIT_WAIT) { cache.limit.first { it == CHANGED } })
            }
        }

    @Test
    fun `start brings the schedule in line with the saved settings`() =
        runBlocking {
            val analysisCharging = CompletableDeferred<Boolean>()
            val scheduler =
                object : IdleScheduler() {
                    override fun analysisChargingChanged(chargingOnly: Boolean) {
                        analysisCharging.complete(chargingOnly)
                    }
                }
            val saved = FakePrefsStore(EngineSettings(WorkPreferences(analysisWhileChargingOnly = false)))
            withEngine(system = { testSystem(it, saved) }, work = testWork(scheduler = scheduler)) { engine ->
                engine.start()

                assertEquals(false, withTimeoutOrNull(LIMIT_WAIT) { analysisCharging.await() })
            }
        }

    @Test
    fun `a pause set during start keeps its resume job`() =
        runBlocking {
            val scheduler = PausedWhileReconciling(clock)
            withEngine(work = testWork(scheduler = scheduler)) { engine ->
                scheduler.settings = engine.settings

                engine.start()
                val calls = withTimeoutOrNull(LIMIT_WAIT) { scheduler.resumes.first { it.size == 2 } }

                assertEquals(listOf("cancel", "resume"), calls)
            }
        }

    @Test
    fun `a closed engine leaves no thread of its own running`() =
        runBlocking {
            val before = Thread.getAllStackTraces().keys
            withEngine { engine ->
                engine.start()
                // Analysis runs on a thread of its own, started by its first slice.
                engine.analysis.slice { false }
            }

            val left = Thread.getAllStackTraces().keys.filter { it !in before && it.name.startsWith("lightview-") }
            left.forEach { it.join(THREAD_WAIT.inWholeMilliseconds) }

            assertEquals(emptyList(), left.filter { it.isAlive }.map { it.name })
        }

    @Test
    fun `the app in sight resumes a model download it still wants`() =
        runBlocking {
            val root = Files.createTempDirectory("engine").toFile()
            ModelWants(LocalFiles(root).modelWants).add(Component.People)
            val started = CompletableDeferred<Unit>()
            withEngine(smart = testSmart(jobs = { started.complete(Unit) }), root = root) { engine ->
                val open = launch { engine.work.whileOpen(emptyFlow()) }

                withTimeout(LIMIT_WAIT) { started.await() }
                open.cancelAndJoin()
            }
        }

    @Test
    fun `an intent the user started shows in sync's asks after the lanes' next step`() =
        runBlocking {
            withEngine { engine ->
                engine.sync.control.turnOn(null)
                engine.settings.pause()
                engine.lanes.pipelines[Lane.Sync]!!.run(Instant.MAX)

                val shown = withTimeoutOrNull(LIMIT_WAIT) { engine.sync.intents.first { it.isNotEmpty() } }

                assertEquals(listOf(IntentKind.TurnOn), shown?.map { it.kind })
            }
        }

    @Test
    fun `an ignored check stays ignored`() =
        runBlocking {
            val store = FakePrefsStore()
            withEngine(system = { testSystem(it, store) }) { engine ->
                engine.health.ignore(CheckKind.PowerSave, true)

                val check = engine.health.checks().single { it.kind == CheckKind.PowerSave }
                assertTrue(check.ignored)
                assertEquals(setOf(CheckKind.PowerSave), store.load().ignoredHealth)
            }
        }

    @Test
    fun `the status counts previews left only in the preview scope`() =
        runBlocking {
            val photos =
                mapOf(
                    "recent.jpg" to testJpeg("2025:07:10 10:00:00"),
                    "old.jpg" to testJpeg("2020:01:01 10:00:00"),
                )
            val scoped = FakePrefsStore(EngineSettings(previewScope = PreviewScope.LastYear))
            withDriveEngine(photos, system = { testSystem(it, scoped) }) { engine, photosId ->
                engine.start()
                engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)

                withTimeout(RUN_WAIT) { engine.lanes.pipelines[Lane.Indexing]!!.run(Instant.MAX) }

                val folder = engine.status.folders().single()
                assertEquals(0L to 1L, folder.pendingMetadata to folder.pendingMasters)
            }
        }

    @Test
    fun `a yes to mobile data ends once its lane finds nothing left`() =
        runBlocking {
            val metered = PhoneState(online = true, metered = true, power = Power.Charging, saver = false)
            val noMobile = FakePrefsStore(EngineSettings(WorkPreferences(onMobile = emptySet())))
            withDriveEngine(
                mapOf("notes.txt" to NOT_MEDIA),
                system = { testSystem(it, noMobile) },
                work = testWork(phone = metered),
            ) { engine, photosId ->
                engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)
                engine.now.check(onMobileData = true)
                assertEquals(emptySet(), engine.now.mobileConsentNeeded(NowAction.Check))

                engine.lanes.pipelines[Lane.Indexing]!!.run(Instant.MAX)

                assertEquals(setOf(MobileData.Indexing), engine.now.mobileConsentNeeded(NowAction.Check))
            }
        }

    @Test
    fun `download previews now ends once its previews are fetched`() =
        runBlocking {
            val onBattery = PhoneState(online = true, metered = false, power = Power.Battery, saver = false)
            val chargingOnly = FakePrefsStore(EngineSettings(work = WorkPreferences(mastersWhileChargingOnly = true)))
            withDriveEngine(
                mapOf("a.jpg" to jpeg()),
                system = { testSystem(it, chargingOnly) },
                work = testWork(phone = onBattery),
            ) { engine, photosId ->
                engine.start()
                engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)
                withTimeout(RUN_WAIT) { engine.lanes.pipelines[Lane.Indexing]!!.run(Instant.MAX) }

                engine.now.downloadPreviews(onMobileData = false)
                assertEquals(Power.Battery, engine.lanes.rules().power(StageId.Previews))

                withTimeout(RUN_WAIT) { engine.lanes.pipelines[Lane.Media]!!.run(Instant.MAX) }

                assertEquals(listOf(0L), engine.status.folders().map { it.pendingMasters })
                assertEquals(Power.Charging, engine.lanes.rules().power(StageId.Previews))
            }
        }

    @Test
    fun `Check now during a pause walks and leaves the pause on`() =
        runBlocking {
            withDriveEngine(mapOf("a.jpg" to jpeg())) { engine, photosId ->
                engine.start()
                engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)
                engine.settings.pause()

                engine.now.check(onMobileData = false)
                withTimeout(RUN_WAIT) { engine.lanes.pipelines[Lane.Indexing]!!.run(Instant.MAX) }

                assertEquals(1, engine.timeline.count(ItemQuery.Timeline))
                assertTrue(engine.settings.value.work.downloadsPaused)
                val media = withTimeout(RUN_WAIT) { engine.lanes.pipelines[Lane.Media]!!.run(Instant.MAX) }
                assertIs<RunOutcome.Paused>(media)
            }
        }

    @Test
    fun `pausing again ends what a now action let through, keeping a timed pause's end`() =
        runBlocking {
            withDriveEngine(mapOf("notes.txt" to NOT_MEDIA)) { engine, photosId ->
                engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)
                val until = clock.instant().plus(Duration.ofHours(1))
                engine.settings.pause(until)
                engine.now.check(onMobileData = false)
                assertEquals(NowAction.Check.unpaused, engine.lanes.rules().unpaused)

                engine.settings.pause()

                assertEquals(emptySet(), engine.lanes.rules().unpaused)
                assertEquals(until, engine.settings.value.work.pausedUntil)
            }
        }

    @Test
    fun `a settings write that changes nothing keeps what runs through the pause`() =
        runBlocking {
            withEngine { engine ->
                engine.settings.pause()
                engine.sync.control.turnOn(null)

                engine.settings.update { it.copy(syncBackup = it.syncBackup) }

                assertTrue(StageId.Keys in engine.lanes.rules().unpaused)
            }
        }

    @Test
    fun `turning sync on during a pause doesn't wait for it`() =
        runBlocking {
            withDriveEngine(mapOf("notes.txt" to NOT_MEDIA)) { engine, _ ->
                engine.settings.pause()

                engine.sync.control.turnOn(null)
                withTimeout(RUN_WAIT) { engine.lanes.pipelines[Lane.Sync]!!.run(Instant.MAX) }

                assertNotEquals(TurnOn.Waiting(Wait.Paused(null)), engine.sync.control.turnOnOutcome())
            }
        }

    @Test
    fun `pausing clears a shown "not checked" notice`() =
        runBlocking {
            val shown = MutableStateFlow<AccessAlert?>(null)
            withDriveEngine(mapOf("a.jpg" to jpeg()), access = { shown.value = it }) { engine, photosId ->
                engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)
                withTimeout(RUN_WAIT) { engine.lanes.pipelines[Lane.Indexing]!!.run(Instant.MAX) }
                clock.advance(Duration.ofDays(4))
                engine.start()
                withTimeout(LIMIT_WAIT) { shown.first { it is AccessAlert.NotChecked } }

                engine.settings.pause()
                withTimeout(LIMIT_WAIT) { shown.first { it == null } }

                engine.settings.resume()
                assertNull(withTimeoutOrNull(PAUSE_WAIT) { shown.first { it != null } }, "told before a walk ran")
            }
        }

    @Test
    fun `a failed access check doesn't stop the next pause's`() =
        runBlocking {
            val checks = MutableStateFlow(0)
            var failing = false
            val access =
                AccessNotices {
                    checks.update { it + 1 }
                    if (failing) error("not shown")
                }
            withEngine(access = access) { engine ->
                engine.start()
                withTimeout(LIMIT_WAIT) { checks.first { it > 0 } }
                failing = true
                engine.settings.pause()
                withTimeout(LIMIT_WAIT) { checks.first { it > 1 } }
                failing = false

                // Again until seen: a resume is missed when the pause after it comes before the engine looks.
                withTimeout(LIMIT_WAIT) {
                    while (checks.value <= 2) {
                        engine.settings.resume()
                        delay(10)
                        engine.settings.pause()
                        delay(10)
                    }
                }
            }
        }

    @Test
    fun `Check now asks the phone's index`() =
        runBlocking {
            withEngine { engine ->
                engine.folders.addPhone()

                engine.now.check(onMobileData = false)

                withTimeout(RUN_WAIT) { engine.work.phoneAsked.first() }
            }
        }

    @Test
    fun `Check now on a phone-only library asks neither mobile data nor a network job`() =
        runBlocking {
            var ownerJobs = 0
            val scheduler =
                object : IdleScheduler() {
                    override fun ownerJob(unmetered: Boolean, estimatedBytes: Long?) {
                        ownerJobs++
                    }
                }
            val metered = PhoneState(online = true, metered = true, power = Power.Charging, saver = false)
            val noMobile = FakePrefsStore(EngineSettings(WorkPreferences(onMobile = emptySet())))
            withEngine(
                system = { testSystem(it, noMobile) },
                work = testWork(phone = metered, scheduler = scheduler),
            ) { engine ->
                engine.folders.addPhone()

                assertEquals(emptySet(), engine.now.mobileConsentNeeded(NowAction.Check))

                engine.now.check(onMobileData = false)
                withTimeout(RUN_WAIT) { engine.work.phoneAsked.first() }
                assertEquals(0, ownerJobs)
            }
        }

    @Test
    fun `a folder added from the visible app is indexed by a job the user started`() =
        runBlocking {
            val asked = mutableListOf<Long?>()
            val scheduler =
                object : IdleScheduler() {
                    override fun ownerJob(unmetered: Boolean, estimatedBytes: Long?) {
                        asked += estimatedBytes
                    }
                }
            val work = testWork(scheduler = scheduler)
            val inFront = WorkPorts(work.phone, { true }, scheduler, work.storage, work.notices)
            withDriveEngine(mapOf("a.jpg" to jpeg()), work = inFront) { engine, photosId ->
                engine.folders.addDrive("user@example.com", photosId, "Photos", cryptKey = null)
            }

            assertEquals(listOf<Long?>(null), asked)
        }

    @Test
    fun `adding the phone's photos asks the phone's index`() =
        runBlocking {
            withEngine { engine ->
                engine.folders.addPhone()

                withTimeout(RUN_WAIT) { engine.work.phoneAsked.first() }
            }
        }

    @Test
    fun `a photo taken while the app was away moves the library's generation on return, and only it`() =
        runBlocking {
            val phone = FakePhoneMedia()
            withEngine(phone = phone) { engine ->
                engine.start()
                engine.folders.addPhone()
                while (engine.phoneIndex.update { true } != null) Unit
                val library = engine.status.library().map { it.libraryGeneration }
                val left = library.first()
                val back = library.first()

                phone.add("DCIM/Camera", "a.jpg", jpeg())
                engine.phoneIndex.update { true }

                assertEquals(left, back)
                assertNotEquals(back, library.first())
            }
        }

    @Test
    fun `a phone photo moved to Android's trash leaves the timeline and shows in the trash`() =
        runBlocking {
            val phone = FakePhoneMedia()
            val phoneId = phone.add("DCIM/Camera", "a.jpg", jpeg())
            withEngine(phone = phone) { engine ->
                engine.start()
                engine.folders.addPhone()
                while (engine.phoneIndex.update { true } != null) Unit
                assertEquals(1, engine.timeline.count(ItemQuery.Timeline))
                val id =
                    engine.timeline
                        .items(ItemQuery.Timeline)
                        .single()
                        .id

                val moved = engine.phoneTrash.trash(listOf(id), TrashMove.ToTrash) { it.single().id == phoneId }
                val until = Instant.parse("2027-01-28T09:00:00Z")
                phone.inTrash = mapOf(phoneId to until)

                assertEquals(1, moved)
                assertEquals(listOf(id to until), engine.phoneItems.trashed().map { it.id to it.trashedUntil })
                assertEquals(0, engine.timeline.count(ItemQuery.Timeline))
            }
        }

    @Test
    fun `an item's faces aren't shown while People is off`() =
        runBlocking {
            withEngine { engine ->
                assertNull(engine.viewer.faces("any"))
            }
        }

    /** Runs [body] on an engine over [root], then closes the engine and deletes the root. */
    private suspend fun withEngine(
        system: (File) -> SystemPorts = { testSystem(it) },
        work: WorkPorts = testWork(),
        smart: SmartPorts = testSmart(),
        auth: Auth = FakeAuth("token"),
        config: EngineConfig = EngineConfig.RELEASE,
        root: File = Files.createTempDirectory("engine").toFile(),
        access: AccessNotices = AccessNotices {},
        phone: FakePhoneMedia = FakePhoneMedia(),
        body: suspend (Engine) -> Unit,
    ) {
        try {
            val library = LibraryPorts(auth, MemorySecret(), phone, access)
            val platform =
                testPlatform(root, clock, auth, system = system(root), work = work, library = library, smart = smart)
            Engine(platform, testDatabases(), Activity(clock), config).use { body(it) }
        } finally {
            root.deleteRecursively()
        }
    }

    /** [withEngine] signed in to a FakeDrive whose "Photos" folder holds [photos]; [body] gets that folder's ID. */
    private suspend fun withDriveEngine(
        photos: Map<String, ByteArray>,
        system: (File) -> SystemPorts = { testSystem(it) },
        work: WorkPorts = testWork(),
        access: AccessNotices = AccessNotices {},
        body: suspend (Engine, String) -> Unit,
    ) {
        val drive = Files.createTempDirectory("drive").toFile()
        try {
            photos.forEach { (path, bytes) ->
                File(drive, "Photos/$path").apply { parentFile.mkdirs() }.writeBytes(bytes)
            }
            FakeDrive(drive).use { server ->
                withEngine(
                    system,
                    work,
                    auth = FakeAuth(server.token),
                    config = EngineConfig(driveApi = server.api),
                    access = access,
                ) {
                    body(it, server.id("Photos"))
                }
            }
        } finally {
            drive.deleteRecursively()
        }
    }

    private class RecordingCache : FakeOriginals() {
        var beforeFirst: () -> Unit = {}
        val limit = MutableStateFlow<Long?>(null)

        override fun limit(bytes: Long) {
            val first = beforeFirst
            beforeFirst = {}
            first()
            limit.value = bytes
        }
    }

    // Pauses from another thread while start reconciles, giving the pause a moment to land first.
    private class PausedWhileReconciling(private val clock: Clock) : IdleScheduler() {
        lateinit var settings: Settings
        val resumes = MutableStateFlow(emptyList<String>())
        private var first = true

        override fun followSettings(onMobile: Set<MobileData>) {
            if (!first) return
            first = false
            val paused = CountDownLatch(1)
            thread {
                val until = clock.instant().plusSeconds(3600)
                runBlocking { settings.update { it.copy(work = it.work.paused(until)) } }
                paused.countDown()
            }
            paused.await(PAUSE_WAIT.inWholeMilliseconds, TimeUnit.MILLISECONDS)
        }

        override fun resumeAfter(after: Duration) = resumes.update { it + "resume" }

        override fun cancelResume() = resumes.update { it + "cancel" }
    }

    private fun jpeg(): ByteArray =
        ByteArrayOutputStream()
            .also { ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "jpg", it) }
            .toByteArray()

    private companion object {
        const val RUNS = 10
        val LIMIT_WAIT = 5.seconds
        val RUN_WAIT = 30.seconds
        val THREAD_WAIT = 5.seconds
        val PAUSE_WAIT = 300.milliseconds
        const val CHANGED = 123L shl 20
        val NOT_MEDIA = "not media".toByteArray()
    }
}
