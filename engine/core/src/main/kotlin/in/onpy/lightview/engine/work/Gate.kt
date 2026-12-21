// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work
import java.time.Instant

/**
 * The stages, in run order within each [Lane]: a stage asked for makes a later one of its lane stop
 * within one file, never another lane's.
 *
 * @property network needs a connection and a sign-in; false for work on the phone alone.
 * @property mobile the switch that allows it on mobile data; null when it moves a few KB at most.
 * @property power the least it waits for unless a switch says otherwise: downloads, uploads and
 *   analysis wait for a battery that isn't low; listing and deriving don't.
 * @property dailyLimited counts against the daily data limit and waits once it is spent.
 * @property systemJob runs only in a scheduler job, whether the app is open or not, so it keeps one
 *   pace: Samsung's process freezer stops long work in an in-process WorkManager worker but leaves
 *   scheduler jobs alone.
 * @property alternates after another stage of its lane ends a slice with more left, it takes the
 *   next slice, so its work follows theirs item by item rather than after all of it.
 */
enum class StageId(
    val lane: Lane,
    val network: Boolean = true,
    val mobile: MobileData? = null,
    val power: Power = Power.Battery,
    val dailyLimited: Boolean = false,
    val systemJob: Boolean = false,
    val alternates: Boolean = false,
) {
    /** Sync's keys: turning sync on or off and who may read the library. */
    Keys(Lane.Sync, power = Power.Low),

    /** What other devices chose; it tells the other lanes what Drive already carries. */
    Choices(Lane.Sync, power = Power.Low),

    /**
     * The library's daily copy in the hidden app folder, the commit point of what sync did; megabytes
     * on a large library, so it follows the backups' switch, though not their charger.
     */
    Copy(Lane.Sync, mobile = MobileData.Backups, dailyLimited = true),

    /** Thumbnails, places and search words from what the phone keeps; first, so asking waits one file. */
    Derive(Lane.Indexing, network = false, power = Power.Low),

    /** Drive folders listed. */
    Walk(Lane.Indexing, mobile = MobileData.Indexing, power = Power.Low),

    /** Details another device uploaded; before [Details], so originals aren't read again. */
    FetchDetails(Lane.Indexing, mobile = MobileData.Indexing, dailyLimited = true),

    /** Details read from the originals' headers. */
    Details(Lane.Indexing, mobile = MobileData.Indexing, dailyLimited = true),

    /** Previews another device uploaded; before [Previews], so originals aren't downloaded again. */
    FetchPreviews(Lane.Media, mobile = MobileData.Previews, dailyLimited = true),

    /** Previews made from downloaded originals. */
    Previews(Lane.Media, mobile = MobileData.Previews, dailyLimited = true),

    /** Faces and photo search, newest first, a slice after each of the previews'. */
    Analysis(Lane.Media, network = false, systemJob = true, alternates = true),

    /** Details and previews backed up to Drive's hidden app folder. */
    Upload(Lane.Backup, mobile = MobileData.Backups, dailyLimited = true),

    /** Long-gone files, archive expiry, kept-store compaction, restored data no file took. */
    Tidy(Lane.Tidy, network = false, power = Power.Charging),
}

/**
 * The user's switches as the gate reads them; what no switch changes is on [StageId].
 *
 * @property power the least power a stage waits for where a switch raises or lowers it.
 */
data class Rules(
    val paused: Boolean,
    val pausedUntil: Instant?,
    val onMobile: Set<MobileData>,
    val power: Map<StageId, Power> = emptyMap(),
    /** Stages a user's action lets through the pause. */
    val unpaused: Set<StageId> = emptySet(),
) {
    fun holds(stage: StageId): Boolean = paused && stage !in unpaused

    fun allowsMobile(stage: StageId): Boolean = stage.mobile?.let { it in onMobile } ?: true

    fun power(stage: StageId): Power = power[stage] ?: stage.power

    companion object {
        /** The settings screen's switches and the user's one-off asks. */
        internal fun of(prefs: WorkPreferences, asks: Asks, now: Instant): Rules =
            Rules(
                paused = prefs.downloadsPaused,
                pausedUntil = prefs.pausedUntil,
                onMobile = prefs.onMobile + asks.mobileOnce?.liveAt(now).orEmpty(),
                power =
                    buildMap {
                        if (prefs.mastersWhileChargingOnly && !asks.previewsNow) {
                            put(StageId.FetchPreviews, Power.Charging)
                            put(StageId.Previews, Power.Charging)
                        }
                        if (prefs.backupsWhileChargingOnly) put(StageId.Upload, Power.Charging)
                        if (prefs.analysisWhileChargingOnly) put(StageId.Analysis, Power.Charging)
                    },
                unpaused = asks.pauseOnce?.liveAt(now).orEmpty(),
            )
    }
}

/** What the phone's power allows, least first; Battery Saver on and not charging counts as [Low]. */
enum class Power { Low, Battery, Charging }

/**
 * @property signedIn also true when no folder needs a sign-in.
 * @property saver Battery Saver is on (and the phone not charging), which makes [power] [Power.Low].
 */
data class Conditions(
    val signedIn: Boolean,
    val online: Boolean,
    val metered: Boolean,
    val power: Power,
    val storageLow: Boolean,
    val saver: Boolean = false,
    val budgetLeft: Long,
    val budgetResetsAt: Instant,
    val systemJob: Boolean = false,
)

sealed interface Wait {
    data class Paused(val until: Instant?) : Wait

    data object SignedOut : Wait

    data object StorageLow : Wait

    data object BatteryLow : Wait

    /**
     * Battery Saver is on, which also raises Android's low-battery level to its own trigger, often well
     * above 15%.
     */
    data object BatterySaver : Wait

    data object Offline : Wait

    data object Memory : Wait

    data object Hot : Wait

    data object Wifi : Wait

    data object Charger : Wait

    data class DailyLimit(val resetsAt: Instant) : Wait

    data object NeedsPassphrase : Wait

    /** Android may hold a [StageId.systemJob] job a while (30 minutes or more on some tablets). */
    data object SystemJob : Wait
}

/** Asked before each file too, so a pause, mobile data or unplugging stops work within one file. */
object Gate {
    /** Null when [stage] may run. Reasons are checked in the order the user acts on them. */
    fun waitFor(stage: StageId, conditions: Conditions, rules: Rules): Wait? {
        val needs = rules.power(stage)
        return when {
            rules.holds(stage) -> Wait.Paused(rules.pausedUntil)
            conditions.storageLow -> Wait.StorageLow
            conditions.power == Power.Low && needs > Power.Low && conditions.saver -> Wait.BatterySaver
            conditions.power == Power.Low && needs > Power.Low -> Wait.BatteryLow
            stage.network && !conditions.signedIn -> Wait.SignedOut
            stage.network && !conditions.online -> Wait.Offline
            stage.network && conditions.metered && !rules.allowsMobile(stage) -> Wait.Wifi
            conditions.power < needs -> Wait.Charger
            stage.systemJob && !conditions.systemJob -> Wait.SystemJob
            conditions.budgetLeft <= 0 && stage.dailyLimited -> Wait.DailyLimit(conditions.budgetResetsAt)
            else -> null
        }
    }
}
