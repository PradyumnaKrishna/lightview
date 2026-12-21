// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.settings

import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.work.LaneAsks
import `in`.onpy.lightview.engine.work.PipelineRequests
import `in`.onpy.lightview.engine.work.ScheduleFollowing
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

/** Where the settings are kept, on the platform. The engine's [Settings] is its only writer. */
interface PrefsStore {
    /** Blocks: called once, while the engine is built off the main thread. */
    fun load(): EngineSettings

    suspend fun update(transform: (EngineSettings) -> EngineSettings): EngineSettings
}

internal interface SettingsEffects {
    /** What a change does, such as waking work it allows; only [after] and [before] together tell. */
    suspend fun changed(before: EngineSettings, after: EngineSettings)

    /** The user paused while already paused, which [changed] can't tell from a write that changes nothing. */
    suspend fun pausedAgain() {}

    /** Brings everything that follows the settings in line with [current], whatever was applied before. */
    suspend fun reconcile(current: EngineSettings)
}

/**
 * The engine's settings: the saved ones, never the defaults, as the store is read when they are built.
 * After that only [update] sets the live copy.
 *
 * @param effects run after every write and on [reconcile], under the same lock, so no change skips them,
 *   they apply in write order and a reconcile never acts on a copy older than the last write. A failure is
 *   logged once the write is kept and the effects reconciled from it; a write from inside them throws, as
 *   it would wait on the lock forever.
 */
class Settings internal constructor(
    private val store: PrefsStore,
    private val today: Today,
    private val log: Logger,
    private val effects: SettingsEffects,
) {
    private val live = MutableStateFlow(store.load())

    private val lock = Mutex()

    val value: EngineSettings get() = live.value

    val flow: StateFlow<EngineSettings> = live.asStateFlow()

    /** For the settings page; licences, the people mode and ignored checks have their own commands. */
    suspend fun update(change: (EngineSettings) -> EngineSettings): EngineSettings {
        check(currentCoroutineContext()[ApplyingEffects] == null) { "settings written from their own effects" }
        return lock.withLock { write(change) }
    }

    /**
     * Brings what follows the settings in line with them, as a process may have died before a change's
     * effects, and ends a timed pause whose resume job didn't run (the app was closed, Doze).
     */
    internal suspend fun reconcile(): EngineSettings =
        lock.withLock {
            val current = live.value
            withContext(ApplyingEffects()) { logged("settings not reconciled") { effects.reconcile(current) } }
            if (current.work.pausedUntil?.isAfter(today.instant()) == false) write(::resumed) else current
        }

    suspend fun resume(): EngineSettings = update(::resumed)

    /** Until [until], or until the user resumes when null. Given while paused, it ends what runs through the pause. */
    suspend fun pause(until: Instant?): EngineSettings = paused { until }

    /** The notification's Pause: until the user resumes, keeping the end of a pause already timed. */
    suspend fun pause(): EngineSettings = paused { it.pausedUntil }

    internal fun previewsSince(settings: EngineSettings = value): Long = settings.previewScope.since(today)

    internal fun <T> part(read: (EngineSettings) -> T, write: (EngineSettings, T) -> EngineSettings): Preference<T> =
        object : Preference<T> {
            override val value: T get() = read(this@Settings.value)

            override suspend fun update(change: (T) -> T): T =
                read(this@Settings.update { write(it, change(read(it))) })
        }

    private suspend fun paused(until: (WorkPreferences) -> Instant?): EngineSettings {
        check(currentCoroutineContext()[ApplyingEffects] == null) { "settings written from their own effects" }
        return lock.withLock {
            val again = live.value.work.downloadsPaused
            write { it.copy(work = it.work.paused(until(it.work))) }.also {
                if (again) withContext(ApplyingEffects()) { logged("pause not applied") { effects.pausedAgain() } }
            }
        }
    }

    // Under the lock.
    private suspend fun write(change: (EngineSettings) -> EngineSettings): EngineSettings {
        val before = live.value
        val after = store.update(change)
        live.value = after
        withContext(ApplyingEffects()) {
            if (!logged("settings effects failed") { effects.changed(before, after) }) {
                logged("settings not reconciled") { effects.reconcile(after) }
            }
        }
        return after
    }

    private suspend fun logged(failure: String, effect: suspend () -> Unit): Boolean =
        try {
            effect()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error(failure, e)
            false
        }

    private class ApplyingEffects : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<ApplyingEffects>
    }
}

private fun resumed(settings: EngineSettings) = settings.copy(work = settings.work.resumed())

/** What the settings do to background work: the schedule follows them, and a change that allows more wakes the lanes. */
internal class WorkSettingsEffects(
    private val schedule: ScheduleFollowing,
    private val work: LaneAsks,
    private val requests: PipelineRequests,
    private val basics: Basics,
) : SettingsEffects {
    // A pause ends what the user's actions let through it; running slices stop before their next file.
    // A timed pause's resume is cancelled last, as it may be the caller.
    override suspend fun changed(before: EngineSettings, after: EngineSettings) =
        withContext(basics.io) {
            val rulesChanged =
                after.work.onMobile != before.work.onMobile ||
                    after.work.mastersWhileChargingOnly != before.work.mastersWhileChargingOnly ||
                    after.work.backupsWhileChargingOnly != before.work.backupsWhileChargingOnly
            val analysisChanged = after.work.analysisWhileChargingOnly != before.work.analysisWhileChargingOnly
            if (rulesChanged) schedule.followSettings(after.work.onMobile)
            if (analysisChanged) schedule.analysisChargingChanged(after.work.analysisWhileChargingOnly)
            val moreWork =
                before.work.downloadsPaused ||
                    rulesChanged ||
                    analysisChanged ||
                    after.previewScope != before.previewScope ||
                    after.syncBackup > before.syncBackup
            val pausing = !before.work.downloadsPaused || before.work.pausedUntil != after.work.pausedUntil
            if (after.work.downloadsPaused && pausing) requests.update { it.copy(pauseOnce = null) }
            if (!after.work.downloadsPaused && moreWork) work.wakeAll()
            if (after.work.pausedUntil != before.work.pausedUntil) followPause(after.work.pausedUntil)
        }

    override suspend fun pausedAgain() {
        withContext(basics.io) { requests.update { it.copy(pauseOnce = null) } }
    }

    override suspend fun reconcile(current: EngineSettings) =
        withContext(basics.io) {
            schedule.followSettings(current.work.onMobile)
            schedule.analysisChargingChanged(current.work.analysisWhileChargingOnly)
            followPause(current.work.pausedUntil)
        }

    // One already over is left to Settings.reconcile's own write: a resume queued for it could end a pause set
    // meanwhile, or, after failed effects, end this one at once.
    private fun followPause(until: Instant?) {
        val now = basics.clock.instant()
        when {
            until == null -> schedule.cancelResume()
            until.isAfter(now) -> schedule.resumeAfter(Duration.between(now, until))
        }
    }
}
