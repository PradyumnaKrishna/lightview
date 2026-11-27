// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Instant

/**
 * The stages of background work, in the order the pipeline takes them, each with what its
 * work needs from the phone ([needs]); [Gate] judges those needs against the user's rules
 * and the phone's state.
 *
 * Choices come first: they are a few KB and bring what tells the later stages what Drive
 * already carries. Fetching comes before Details and Previews, so bytes another device
 * already uploaded are taken from Drive instead of read again from originals. Local work
 * follows Details so tiles appear; Upload comes after everything that makes kept data.
 */
enum class StageId(val needs: Needs) {
    Keys(Needs()),

    Choices(Needs()),

    Walk(Needs(setOf(DataKind.Check))),

    /**
     * Details other devices put in Drive. Fetching is split by kind so each follows its own
     * mobile-data switch: details from Drive go as details from originals do. Never waits
     * for the charger.
     */
    FetchDetails(Needs(setOf(DataKind.Details), budgeted = true)),

    /**
     * Previews other devices put in Drive, of content kept here already: after
     * [FetchDetails], as a preview merges only into kept content. Follows the previews'
     * mobile-data switch, never the charger.
     */
    FetchPreviews(Needs(setOf(DataKind.Previews), budgeted = true)),

    /** Details read from originals. */
    Details(Needs(setOf(DataKind.Details), budgeted = true)),

    Local(Needs(network = false)),

    /** Previews made from originals. */
    Previews(Needs(setOf(DataKind.Previews), Charger.Previews, budgeted = true)),

    Upload(Needs(setOf(DataKind.Backup), Charger.Backups, budgeted = true)),

    Copy(Needs(setOf(DataKind.Backup), Charger.Backups, budgeted = true)),

    /**
     * Smart features: faces and image vectors from kept previews, on the phone alone, after
     * everything else so it never delays it. Hours of work on a first pass, so it runs only
     * in runs the system's job scheduler started, or the app's own while it is in front
     * ([Needs.systemJob]).
     */
    Analysis(Needs(charger = Charger.Analysis, network = false, systemJob = true)),
}

/**
 * What a stage's work needs to run: a network when [network], mobile data allowed for every
 * kind in [mobile] when the network is metered (none: a few KB, any network), the charger
 * when the user's [charger] switch says so, room under the daily limit when [budgeted], and
 * a run of its own job, which only the system's job scheduler starts, or the app in front,
 * when [systemJob]: Samsung's process freezer stops long work started inside a process that
 * runs in the background (a WorkManager worker run in-process), but leaves a job the
 * scheduler started alone, and the app on screen. Such a stage is never a follow-up's
 * ([nextRequest]); the platform queues its job.
 */
data class Needs(
    val mobile: Set<DataKind> = emptySet(),
    val charger: Charger = Charger.None,
    val budgeted: Boolean = false,
    val network: Boolean = true,
    val systemJob: Boolean = false,
) {
    init {
        require(network || mobile.isEmpty()) { "Work on the phone uses no mobile data" }
    }
}

/** A metered network (a hotspot, metered Wi-Fi) counts as mobile data. */
enum class DataKind {
    Opened,

    /** Looking for new photos: listing folders. */
    Check,

    /** Reading photo details from originals. */
    Details,

    /** Downloading previews. */
    Previews,

    /** Backing up details and previews to Drive. */
    Backup,
    ;

    companion object {
        /** On mobile data unless the user says otherwise: opening photos and looking for new ones. */
        val ON_MOBILE_BY_DEFAULT: Set<DataKind> = setOf(Opened, Check)
    }
}

enum class Charger {
    None,

    /** Previews only while charging. */
    Previews,

    /** Backups only while charging. */
    Backups,

    /** Smart features' analysis only while charging. */
    Analysis,
}

/**
 * The user's settings as the gate reads them.
 *
 * @property paused background work is paused, until [pausedUntil] or until resumed.
 * @property onMobile the kinds of work that may use mobile data now: the user's switches,
 *   and any the user allowed once for work they started ([MobileGrant]).
 */
data class Rules(
    val paused: Boolean,
    val pausedUntil: Instant?,
    val onMobile: Set<DataKind>,
    val previewsWhileCharging: Boolean,
    val backupsWhileCharging: Boolean,
    val analysisWhileCharging: Boolean = true,
)

/**
 * The phone's state when the gate is asked.
 *
 * @property signedIn the library's sources and Drive can be read: signed in, or no folder needs it.
 * @property metered the network is metered (mobile data, or a hotspot).
 * @property storageLow storage is below the floor background work keeps free.
 * @property batteryLow the battery is low and not on power, as Android judges it.
 * @property budgetLeft bytes left today under the daily limit; [budgetResetsAt] when the next day starts.
 * @property systemJob the run asking is the system-started job that [Needs.systemJob]
 *   stages run in; [Pipeline.run] sets it per run.
 * @property inFront the app is on screen now, which also lets [Needs.systemJob] stages run
 *   in the app's own run; [Pipeline.run] asks it at every look, so leaving ends them.
 */
data class Conditions(
    val signedIn: Boolean,
    val online: Boolean,
    val metered: Boolean,
    val onCharger: Boolean,
    val storageLow: Boolean,
    val batteryLow: Boolean,
    val budgetLeft: Long,
    val budgetResetsAt: Instant,
    val systemJob: Boolean = false,
    val inFront: Boolean = false,
)

/** Why a stage with work waits instead of running; shown with the stage. */
sealed interface Wait {
    /** The user paused background work, until [until] or until they resume. */
    data class Paused(val until: Instant?) : Wait

    data object SignedOut : Wait

    data object StorageLow : Wait

    /** The battery is low: work waits until it is charged a little, or on power. */
    data object BatteryLow : Wait

    data object Offline : Wait

    /** Analysis stopped for want of memory; it tries again in a minute. */
    data object Memory : Wait

    /** Analysis stopped while the phone cools; it tries again in a minute. */
    data object Hot : Wait

    data object Wifi : Wait

    data object Charger : Wait

    /** Today's data limit is reached; it resets at [resetsAt]. */
    data class DailyLimit(val resetsAt: Instant) : Wait

    data object NeedsPassphrase : Wait

    /**
     * The work runs only in a run the system's job scheduler starts, or with the app in front
     * ([Needs.systemJob]); Android may hold that job a while (Samsung tablets, 30 minutes or more).
     */
    data object SystemJob : Wait
}

/** Whether work with these needs may use mobile data under [rules]. */
fun Needs.mayUseMobile(rules: Rules): Boolean = rules.onMobile.containsAll(mobile)

/** Asked before each file too, so a pause, mobile data or unplugging stops work within one file. */
object Gate {
    /**
     * What work with [needs] waits for under [rules] and [conditions], or null when it may
     * run. A pause and a low battery hold every stage, local work too. Reasons are in the
     * order the user acts on them: a pause, storage, the battery, the sign-in, a network,
     * the charger, the system's scheduler, then the limit.
     */
    fun waitFor(needs: Needs, conditions: Conditions, rules: Rules): Wait? {
        val onMobile = needs.mayUseMobile(rules)
        val charger =
            when (needs.charger) {
                Charger.None -> false
                Charger.Previews -> rules.previewsWhileCharging
                Charger.Backups -> rules.backupsWhileCharging
                Charger.Analysis -> rules.analysisWhileCharging
            }
        return when {
            rules.paused -> Wait.Paused(rules.pausedUntil)
            conditions.storageLow -> Wait.StorageLow
            conditions.batteryLow -> Wait.BatteryLow
            needs.network && !conditions.signedIn -> Wait.SignedOut
            needs.network && !conditions.online -> Wait.Offline
            needs.network && conditions.metered && !onMobile -> Wait.Wifi
            charger && !conditions.onCharger -> Wait.Charger
            needs.systemJob && !conditions.systemJob && !conditions.inFront -> Wait.SystemJob
            needs.budgeted && conditions.budgetLeft <= 0 -> Wait.DailyLimit(conditions.budgetResetsAt)
            else -> null
        }
    }
}
