// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import `in`.onpy.lightview.engine.backup.BackupPorts
import `in`.onpy.lightview.engine.backup.sync.SyncNotices
import `in`.onpy.lightview.engine.backup.sync.SyncProblem
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo
import `in`.onpy.lightview.engine.backup.sync.state.IntentSecrets
import `in`.onpy.lightview.engine.backup.sync.state.Milestone
import `in`.onpy.lightview.engine.browse.BrowsePorts
import `in`.onpy.lightview.engine.browse.FakePhoneMedia
import `in`.onpy.lightview.engine.browse.testBrowse
import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.common.UnlockedSecretStore
import `in`.onpy.lightview.engine.data.db.Databases
import `in`.onpy.lightview.engine.data.db.FreeSpace
import `in`.onpy.lightview.engine.data.db.LocalFiles
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.library.LibraryPorts
import `in`.onpy.lightview.engine.library.connections.Auth
import `in`.onpy.lightview.engine.library.connections.FakeAuth
import `in`.onpy.lightview.engine.media.MediaPorts
import `in`.onpy.lightview.engine.media.places.Places
import `in`.onpy.lightview.engine.media.preview.FakeCodec
import `in`.onpy.lightview.engine.models.FakeRuntime
import `in`.onpy.lightview.engine.models.PhoneOriginals
import `in`.onpy.lightview.engine.models.PixelDecoder
import `in`.onpy.lightview.engine.smart.FaceImages
import `in`.onpy.lightview.engine.smart.ModelJobs
import `in`.onpy.lightview.engine.smart.SmartPorts
import `in`.onpy.lightview.engine.smart.analysis.PhoneLoad
import `in`.onpy.lightview.engine.system.SystemPorts
import `in`.onpy.lightview.engine.system.diagnostics.BuildInfo
import `in`.onpy.lightview.engine.system.health.DeviceFacts
import `in`.onpy.lightview.engine.system.health.StandbyBucket
import `in`.onpy.lightview.engine.system.settings.FakePrefsStore
import `in`.onpy.lightview.engine.system.settings.PrefsStore
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.Next
import `in`.onpy.lightview.engine.work.PhoneState
import `in`.onpy.lightview.engine.work.Power
import `in`.onpy.lightview.engine.work.RunOutcome
import `in`.onpy.lightview.engine.work.Scheduler
import `in`.onpy.lightview.engine.work.WorkNotices
import `in`.onpy.lightview.engine.work.WorkPorts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.time.TimeSource

/**
 * A platform for the [Engine] on the JVM: the phone online on Wi-Fi and charging, the app out of sight,
 * no background jobs, nothing shown, secrets in memory and no phone media. A test replaces a group by
 * name, such as `system = testSystem(root, prefs = store)`.
 */
fun testPlatform(
    root: File,
    clock: Clock,
    auth: Auth = FakeAuth("token"),
    basics: Basics = testBasics(clock),
    system: SystemPorts = testSystem(root),
    work: WorkPorts = testWork(),
    library: LibraryPorts = LibraryPorts(auth, MemorySecret(), FakePhoneMedia()) {},
    media: MediaPorts =
        MediaPorts({ File(System.getProperty("lightview.places")).inputStream().use(Places::load) }, FakeCodec()),
    smart: SmartPorts = testSmart(),
    backup: BackupPorts =
        BackupPorts(MemorySecret(), MemoryUnlockedSecret(), MemorySecret(), MemoryIntentSecrets(), SilentNotices) {
            DeviceInfo("Test phone", "Test", "test")
        },
): Platform = Platform(basics, system, work, library, media, smart, backup)

/** Elapsed time is the JVM's own, so moving [clock] doesn't move it. */
fun testBasics(clock: Clock, io: CoroutineDispatcher = Dispatchers.IO): Basics =
    Basics(clock, { ZoneOffset.UTC }, TimeSource.Monotonic, Logger.None, io)

fun testDatabases(
    catalog: SqlDriver = TestSqliteDriver(),
    derived: SqlDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY),
): Databases =
    Databases(
        catalog,
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY),
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY),
        derived,
    )

fun testSystem(root: File, prefs: PrefsStore = FakePrefsStore(), browse: BrowsePorts = testBrowse()): SystemPorts =
    SystemPorts(LocalFiles(root), FreeSpace { Long.MAX_VALUE }, prefs, TestBuild, { FACTS }, { emptyList() }, browse)

fun testWork(
    phone: PhoneState = PhoneState(online = true, metered = false, power = Power.Charging, saver = false),
    scheduler: Scheduler = IdleScheduler(),
): WorkPorts = WorkPorts(MutableStateFlow(phone), { false }, scheduler, SilentNotices)

fun testSmart(faceImages: FaceImages = NoFaceImages, jobs: ModelJobs = ModelJobs {}): SmartPorts =
    SmartPorts(
        runtimes = { FakeRuntime() },
        pixels = PixelDecoder { _, _ -> null },
        phoneLoad = PhoneLoad.Idle,
        phoneOriginals = PhoneOriginals.NONE,
        faceImages = faceImages,
        capable = { true },
        jobs = jobs,
    )

/** Schedules nothing; a test overrides what it watches. */
open class IdleScheduler : Scheduler {
    override fun followSettings(onMobile: Set<MobileData>) = Unit

    override fun nextPeriodicRun(): Flow<Instant?> = flowOf(null)

    override fun runNow(delay: Duration) = Unit

    override fun ownerJob(unmetered: Boolean, estimatedBytes: Long) = Unit

    override fun after(next: Next, replaceWaiting: Boolean) = Unit

    override fun resumeAfter(after: Duration) = Unit

    override fun cancelResume() = Unit

    override fun analysisAfter(outcome: RunOutcome, chargingOnly: Boolean, now: Instant, finishing: Int?) = Unit

    override fun analysisChargingChanged(chargingOnly: Boolean) = Unit
}

internal object SilentNotices : WorkNotices, SyncNotices {
    override fun clearLeftOverWork() = Unit

    override fun problem(problem: SyncProblem?) = Unit

    override fun reached(milestone: Milestone) = Unit

    override fun deletedFromDrive() = Unit
}

internal class MemorySecret : SecretStore {
    private var text: String? = null

    override fun save(text: String) {
        this.text = text
    }

    override fun load(): String? = text

    override fun delete() {
        text = null
    }
}

internal class MemoryUnlockedSecret : UnlockedSecretStore {
    private var text: String? = null

    override fun save(text: String): Boolean {
        this.text = text
        return true
    }

    override fun load(): UnlockedSecretStore.Read =
        text?.let { UnlockedSecretStore.Read.Value(it) } ?: UnlockedSecretStore.Read.None
}

class MemoryIntentSecrets : IntentSecrets {
    val texts = mutableMapOf<String, String>()

    override fun load(name: String): String? = texts[name]

    override fun save(name: String, text: String) {
        texts[name] = text
    }

    override fun delete(name: String) {
        texts.remove(name)
    }

    override fun names(): Set<String> = texts.keys.toSet()
}

internal object NoFaceImages : FaceImages {
    override fun cached(face: FaceKey, contentKey: String): File? = null

    override fun crop(face: FaceKey, contentKey: String, phoneId: Long?): File? = null

    override fun prune(faces: Collection<String>) = Unit
}

private object TestBuild : BuildInfo {
    override val versionCode: Long = 1

    override val fingerprint: String = "test"
}

private val FACTS =
    DeviceFacts(
        batteryExempt = true,
        rationed = false,
        bucket = StandbyBucket.Active,
        powerSave = false,
        backgroundRestricted = false,
        samsung = false,
        freeBytes = Long.MAX_VALUE,
    )
