// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.settings

import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.common.Logger
import `in`.onpy.lightview.engine.common.Today
import `in`.onpy.lightview.engine.work.LaneAsks
import `in`.onpy.lightview.engine.work.ScheduleFollowing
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

    suspend fun update(change: (EngineSettings) -> EngineSettings): EngineSettings {
        check(currentCoroutineContext()[ApplyingEffects] == null) { "settings written from their own effects" }
        return lock.withLock { write(change) }
    }

    /**
     * Brings what follows the settings in line with them, as a process may have died before a change's
     * effects, and ends a timed pause whose resume job didn't run (the app was closed, Doze).
     */
    suspend fun reconcile(): EngineSettings =
        lock.withLock {
            val current = live.value
            withContext(ApplyingEffects()) { logged("settings not reconciled") { effects.reconcile(current) } }
            if (current.pausedUntil?.isAfter(today.instant()) == false) write(::resumed) else current
        }

    /** Asking for work is asking for downloads, so it ends a pause too, timed or not. */
    suspend fun resume(): EngineSettings = update(::resumed)

    /** Until the user resumes; a timed pause loses its end. */
    suspend fun pause(): EngineSettings = update { it.copy(downloadsPaused = true, pausedUntil = null) }

    fun previewsSince(settings: EngineSettings = value): Long = settings.previewScope.since(today.dateTime())

    private fun resumed(settings: EngineSettings) = settings.copy(downloadsPaused = false, pausedUntil = null)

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

/** What the settings do to background work: the schedule follows them, and a change that allows more wakes the lanes. */
internal class WorkSettingsEffects(
    private val schedule: ScheduleFollowing,
    private val work: LaneAsks,
    private val basics: Basics,
) : SettingsEffects {
    // A pause needs nothing: running slices stop before their next file, as the gate asks. A timed
    // pause's resume is cancelled last, as it may be the caller.
    override suspend fun changed(before: EngineSettings, after: EngineSettings) =
        withContext(basics.io) {
            val rulesChanged =
                after.onMobile != before.onMobile ||
                    after.mastersWhileChargingOnly != before.mastersWhileChargingOnly ||
                    after.backupsWhileChargingOnly != before.backupsWhileChargingOnly
            val analysisChanged = after.analysisWhileChargingOnly != before.analysisWhileChargingOnly
            if (rulesChanged) schedule.followSettings(after.onMobile)
            if (analysisChanged) schedule.analysisChargingChanged(after.analysisWhileChargingOnly)
            val moreWork =
                before.downloadsPaused ||
                    rulesChanged ||
                    analysisChanged ||
                    after.previewScope != before.previewScope ||
                    after.syncBackup > before.syncBackup
            if (!after.downloadsPaused && moreWork) work.wakeAll()
            if (after.pausedUntil != before.pausedUntil) followPause(after.pausedUntil)
        }

    override suspend fun reconcile(current: EngineSettings) =
        withContext(basics.io) {
            schedule.followSettings(current.onMobile)
            schedule.analysisChargingChanged(current.analysisWhileChargingOnly)
            followPause(current.pausedUntil)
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
