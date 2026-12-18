// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import `in`.onpy.lightview.engine.android.auth.google.DriveAccess
import `in`.onpy.lightview.engine.android.engine
import `in`.onpy.lightview.engine.android.platform.PhoneSignals
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.backup.sync.LibrarySync
import `in`.onpy.lightview.engine.backup.sync.SyncStatus
import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.library.folders.Folders
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.work.Asks
import `in`.onpy.lightview.engine.work.Lane
import `in`.onpy.lightview.engine.work.Lanes
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.MobileGrant
import `in`.onpy.lightview.engine.work.NowAction
import `in`.onpy.lightview.engine.work.Pipeline
import `in`.onpy.lightview.engine.work.PipelineRequests
import `in`.onpy.lightview.engine.work.Rules
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.StageState
import `in`.onpy.lightview.engine.work.Wait
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/** @param resume ends a pause, as asking for work does, returning the settings then. */
internal class NowActions(
    private val database: CatalogDatabase,
    private val lanes: Lanes,
    private val stages: List<Pipeline.Stage>,
    private val requests: PipelineRequests,
    private val sync: LibrarySync,
    private val folders: Folders,
    private val drive: DriveAccess,
    private val schedule: Schedule,
    private val work: WorkLoop,
    private val phone: () -> PhoneSignals.State,
    private val rules: (EngineSettings) -> Rules,
    private val settings: () -> EngineSettings,
    private val resume: suspend () -> EngineSettings,
    private val budget: () -> DownloadBudget,
    private val dailyLimit: () -> Wait.DailyLimit,
    private val previewsSince: (EngineSettings) -> Long,
    private val previewEstimates: suspend () -> List<PreviewEstimate>,
    private val clock: Clock,
) {
    /** Call from the visible app: Android schedules a user-initiated job only then. */
    suspend fun indexNow(onMobileData: Boolean): Start =
        startOwnerJob(NowAction.Check, onMobileData) { it.copy(walkSince = clock.instant()) }

    suspend fun readDetailsNow(onMobileData: Boolean): Start = startOwnerJob(NowAction.ReadDetails, onMobileData) { it }

    suspend fun downloadPreviewsNow(onMobileData: Boolean): Start =
        startOwnerJob(NowAction.DownloadPreviews, onMobileData) {
            it.copy(previewsNow = true)
        }

    suspend fun syncNow(onMobileData: Boolean): SyncStatus {
        val allowing = if (onMobileData) allowOnce(NowAction.Sync) else null
        return withContext(Dispatchers.IO) {
            sync.syncNow().also { allowing?.let(requests::update) }
        }
    }

    /** A network that is metered but offline asks nothing. */
    suspend fun mobileConsentNeeded(action: NowAction): Set<MobileData> =
        withContext(Dispatchers.IO) {
            val phone = phone()
            action.consentNeeded(phone.online && phone.metered, rules(settings()).onMobile) { id ->
                stages.any { it.id == id && hasWork(it) }
            }
        }

    // A stage whose count fails (a bug the pipeline reports) counts as having work, so the user is asked.
    private suspend fun hasWork(stage: Pipeline.Stage): Boolean =
        try {
            stage.pending() != null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            true
        }

    // Applied in the same update that records the work asked for, and stamped as it is written, so
    // the step that ends the grant has seen it.
    private suspend fun allowOnce(action: NowAction): (Asks) -> Asks {
        val kinds = mobileConsentNeeded(action)
        if (kinds.isEmpty()) return { it }
        val until = dailyLimit().resetsAt
        return { it.copy(mobileOnce = MobileGrant.given(it.mobileOnce, kinds, clock.instant(), until)) }
    }

    // A grant ended wakes the app's loop, so the status shows what waits for Wi-Fi now.
    fun endGrant(lane: Lane, stages: List<StageState>, at: Instant) {
        val grant = requests.get().mobileOnce ?: return
        val left = grant.after(stages, at, lane)
        if (left == grant) return
        requests.update { it.copy(mobileOnce = it.mobileOnce?.after(stages, at, lane)) }
        work.wakeUp()
    }

    suspend fun walkNow() {
        resume()
        withContext(Dispatchers.IO) { requests.update { it.copy(walkSince = clock.instant()) } }
        work.ask(StageId.Walk)
    }

    private suspend fun signedOutOfDrive(): Boolean =
        drive.account.value == null && withContext(Dispatchers.IO) { folders.hasDriveFolders() }

    // Asking for work is asking for downloads, so it also ends a pause.
    private suspend fun startOwnerJob(action: NowAction, onMobileData: Boolean, asks: (Asks) -> Asks): Start {
        if (signedOutOfDrive()) return Start.SignedOut
        val settings = resume()
        val allowing = if (onMobileData) allowOnce(action) else { it -> it }
        withContext(Dispatchers.IO) {
            // Asked for before the grant is written: a step between them would see the grant
            // without the work, and end it.
            action.stages.forEach(lanes::request)
            requests.update { allowing(asks(it)) }
            work.wakeUp()
            val onMobile = rules(settings).onMobile
            schedule.ownerJob(action.kinds.none { it in onMobile }, ownerJobBytes(settings))
        }
        return Start.Started
    }

    private suspend fun ownerJobBytes(settings: EngineSettings): Long {
        val details =
            database.workQueries
                .folderProgress(previewsSince(settings))
                .executeAsList()
                .sumOf { it.pending }
        val previews = previewEstimates().first { it.scope == settings.previewScope }.downloadBytes
        return minOf(details * TYPICAL_HEADER_BYTES + previews, budget().roomToday())
    }

    private companion object {
        /** Measured about 130 KB per file on the fixtures. */
        const val TYPICAL_HEADER_BYTES = 150_000L
    }
}
