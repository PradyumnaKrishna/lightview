// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/**
 * Work the user asks for now, from the visible app.
 *
 * @param resume ends a pause, as asking for work does, returning the settings then.
 * @param signedOut true when Drive folders wait for a sign-in.
 */
internal class NowActions(
    private val stages: List<Pipeline.Stage>,
    private val requests: PipelineRequests,
    private val work: LaneAsks,
    private val runs: LaneRuns,
    private val phone: StateFlow<PhoneState>,
    private val settings: () -> EngineSettings,
    private val resume: suspend () -> EngineSettings,
    private val budget: DownloadBudget,
    private val estimate: suspend (EngineSettings) -> Long,
    private val signedOut: suspend () -> Boolean,
    private val basics: Basics,
) {
    private val clock = basics.clock

    /** Call from the visible app: Android schedules a user-initiated job only then. */
    suspend fun indexNow(onMobileData: Boolean): Start =
        startOwnerJob(NowAction.Check, onMobileData) { it.copy(walkSince = clock.instant()) }

    suspend fun readDetailsNow(onMobileData: Boolean): Start = startOwnerJob(NowAction.ReadDetails, onMobileData) { it }

    suspend fun downloadPreviewsNow(onMobileData: Boolean): Start =
        startOwnerJob(NowAction.DownloadPreviews, onMobileData) {
            it.copy(previewsNow = true)
        }

    /** A network that is metered but offline asks nothing. */
    suspend fun mobileConsentNeeded(action: NowAction): Set<MobileData> =
        withContext(basics.io) {
            val phone = phone.value
            val onMobile = Rules.of(settings(), requests.get(), clock.instant()).onMobile
            action.consentNeeded(phone.online && phone.metered, onMobile) { id ->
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

    /** Runs [run] on IO, with mobile data for [action]'s work this once when [onMobileData]. */
    suspend fun <T> withMobileOnce(action: NowAction, onMobileData: Boolean, run: suspend () -> T): T {
        val allowing = if (onMobileData) allowOnce(action) else null
        return withContext(basics.io) { run().also { allowing?.let(requests::update) } }
    }

    /**
     * Mobile data for [action]'s work this once, until the daily limit resets. Apply it in the same
     * update that records the work asked for: it is stamped as it is written, so the step that ends
     * the grant has seen it.
     */
    private suspend fun allowOnce(action: NowAction): (Asks) -> Asks {
        val kinds = mobileConsentNeeded(action)
        if (kinds.isEmpty()) return { it }
        val until = budget.resetsAt()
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
        withContext(basics.io) { requests.update { it.copy(walkSince = clock.instant()) } }
        work.ask(StageId.Walk)
    }

    private suspend fun startOwnerJob(action: NowAction, onMobileData: Boolean, asks: (Asks) -> Asks): Start {
        if (signedOut()) return Start.SignedOut
        val settings = resume()
        val allowing = if (onMobileData) allowOnce(action) else { it -> it }
        withContext(basics.io) {
            // Asked for before the grant is written, as a step between them would see the grant without
            // the work and end it; and the lanes wake only after both, so none looks without the grant.
            action.stages.forEach(work::record)
            requests.update { allowing(asks(it)) }
            work.wakeUp()
            val onMobile = Rules.of(settings, requests.get(), clock.instant()).onMobile
            runs.ownerJob(action.kinds.none { it in onMobile }, minOf(estimate(settings), budget.roomToday()))
        }
        return Start.Started
    }
}

/**
 * @property always kinds needed whatever is pending: Check lists folders no walk is due for, and
 *   reads details of files not listed yet.
 */
enum class NowAction(val always: Set<MobileData>, val stages: Set<StageId>) {
    Check(setOf(MobileData.Indexing), setOf(StageId.Walk, StageId.FetchDetails, StageId.Details)),

    ReadDetails(emptySet(), setOf(StageId.FetchDetails, StageId.Details)),

    DownloadPreviews(emptySet(), setOf(StageId.FetchPreviews, StageId.Previews)),

    Sync(emptySet(), setOf(StageId.FetchDetails, StageId.FetchPreviews, StageId.Upload)),
    ;

    val kinds: Set<MobileData> get() = always + stages.mapNotNull { it.mobile }

    /** None unless [metered]: on Wi-Fi no yes is needed, and offline the work just waits. */
    suspend fun consentNeeded(
        metered: Boolean,
        onMobile: Set<MobileData>,
        hasWork: suspend (StageId) -> Boolean,
    ): Set<MobileData> {
        if (!metered) return emptySet()
        val pending = stages.filter { hasWork(it) }.mapNotNullTo(mutableSetOf()) { it.mobile }
        return always + pending - onMobile
    }
}

enum class Start {
    Started,

    SignedOut,
}
