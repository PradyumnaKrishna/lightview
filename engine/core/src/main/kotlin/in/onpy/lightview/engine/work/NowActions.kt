// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import `in`.onpy.lightview.engine.common.Basics
import `in`.onpy.lightview.engine.common.Preference
import `in`.onpy.lightview.engine.work.budget.DownloadBudget
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Work the user asks for now, from the visible app.
 */
class NowActions internal constructor(
    private val stages: List<Pipeline.Stage>,
    private val requests: PipelineRequests,
    private val work: LaneAsks,
    private val runs: LaneRuns,
    private val phone: StateFlow<PhoneState>,
    private val prefs: Preference<WorkPreferences>,
    private val budget: DownloadBudget,
    private val remote: Remote,
    private val basics: Basics,
) {
    /** Cloud folders the user's own jobs talk to. */
    internal interface Remote {
        suspend fun present(): Boolean

        suspend fun signedOut(): Boolean

        /** The bytes the given stages may download. */
        suspend fun estimate(stages: Set<StageId>): Long
    }

    private val clock = basics.clock

    private val rules: Rules get() = Rules.of(prefs.value, requests.get(), clock.instant())

    /**
     * Call from the visible app: Android schedules a user-initiated job only then. The phone's photos are
     * looked at too, first, so a signed-out Drive doesn't hold them. With no cloud folders, only the phone's
     * index runs — no network job or mobile-data prompt.
     */
    suspend fun check(onMobileData: Boolean): Start {
        work.askPhone()
        if (!remote.present()) return runPhoneOnly()
        return startOwnerJob(NowAction.Check, onMobileData) { it.copy(walkSince = clock.instant()) }
    }

    suspend fun readDetails(onMobileData: Boolean): Start {
        work.askPhone()
        if (!remote.present()) return runPhoneOnly()
        return startOwnerJob(NowAction.ReadDetails, onMobileData) { it }
    }

    private suspend fun runPhoneOnly(): Start {
        if (prefs.value.downloadsPaused) {
            withContext(basics.io) {
                requests.update { it.lettingThrough(setOf(StageId.Derive), clock.instant()) }
            }
            work.wakeUp()
        }
        return Start.Started
    }

    suspend fun downloadPreviews(onMobileData: Boolean): Start {
        if (!remote.present()) return Start.Started
        return startOwnerJob(NowAction.DownloadPreviews, onMobileData) {
            it.copy(previewsNow = true)
        }
    }

    /** A network that is metered but offline asks nothing. */
    suspend fun mobileConsentNeeded(action: NowAction): Set<MobileData> =
        withContext(basics.io) {
            if (action != NowAction.Sync && !remote.present()) return@withContext emptySet()
            val phone = phone.value
            action.consentNeeded(phone.online && phone.metered, rules.onMobile) { id ->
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
    internal suspend fun <T> withMobileOnce(action: NowAction, onMobileData: Boolean, run: suspend () -> T): T {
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

    internal suspend fun walk() {
        withContext(basics.io) {
            val now = clock.instant()
            requests.update { it.copy(walkSince = now).lettingThrough(NowAction.Check.unpaused, now) }
        }
        work.ask(StageId.Walk)
        // A folder added or an account signed in from the visible app: its first index may take hours, and
        // only a job the user started goes on so long with the app closed. How much is there isn't known yet.
        if (work.inFront && remote.present() && !remote.signedOut()) {
            withContext(basics.io) {
                // It replaces a job under way, whose own mobile data still counts.
                runs.ownerJob(unmetered = rules.onMobile.isEmpty(), estimatedBytes = null)
            }
        }
    }

    private suspend fun startOwnerJob(action: NowAction, onMobileData: Boolean, asks: (Asks) -> Asks): Start {
        if (remote.signedOut()) return Start.SignedOut
        val allowing = if (onMobileData) allowOnce(action) else { it -> it }
        withContext(basics.io) {
            // Asked for before the grant is written, as a step between them would see the grant without
            // the work and end it; and the lanes wake only after both, so none looks without the grant.
            action.stages.forEach(work::record)
            requests.update { allowing(asks(it)).lettingThrough(action.unpaused, clock.instant()) }
            work.wakeUp()
            // While paused, only what the action lets through the pause runs.
            val running = if (prefs.value.downloadsPaused) action.unpaused else StageId.entries.toSet()
            runs.ownerJob(action.needsUnmetered(rules), minOf(remote.estimate(running), budget.roomToday()))
        }
        return Start.Started
    }
}

/**
 * @property always kinds needed whatever is pending: Check lists folders no walk is due for, and
 *   reads details of files not listed yet.
 * @param alsoUnpaused what its stages need to run through a pause beside them: local work from what
 *   they read, or sync's commands.
 */
enum class NowAction(val always: Set<MobileData>, val stages: Set<StageId>, vararg alsoUnpaused: StageId) {
    Check(setOf(MobileData.Indexing), setOf(StageId.Walk, StageId.FetchDetails, StageId.Details), StageId.Derive),

    ReadDetails(emptySet(), setOf(StageId.FetchDetails, StageId.Details), StageId.Derive),

    DownloadPreviews(emptySet(), setOf(StageId.FetchPreviews, StageId.Previews)),

    Sync(emptySet(), setOf(StageId.FetchDetails, StageId.FetchPreviews, StageId.Upload), StageId.Keys, StageId.Choices),
    ;

    val unpaused: Set<StageId> = stages + alsoUnpaused

    val kinds: Set<MobileData> get() = always + stages.mapNotNull { it.mobile }

    fun needsUnmetered(rules: Rules): Boolean = kinds.none { it in rules.onMobile }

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
