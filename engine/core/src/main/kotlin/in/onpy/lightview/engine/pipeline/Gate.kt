// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Instant

/**
 * In run order. Choices come first as they tell later stages what Drive already carries; fetching
 * precedes Details and Previews so bytes another device uploaded aren't read again from originals.
 */
enum class StageId(val needs: Needs) {
    Keys(Needs()),

    Choices(Needs()),

    /** The phone's own photos: listed as they change, with no network, downloads or budget. */
    Phone(Needs(network = false)),

    Walk(Needs(setOf(DataKind.Check))),

    /** Split from previews so each follows its own mobile-data switch. */
    FetchDetails(Needs(setOf(DataKind.Check), budgeted = true)),

    /** After [FetchDetails]: a preview merges only into kept content. */
    FetchPreviews(Needs(setOf(DataKind.Previews), budgeted = true)),

    Details(Needs(setOf(DataKind.Check), budgeted = true)),

    Local(Needs(network = false)),

    Previews(Needs(setOf(DataKind.Previews), Charger.Previews, budgeted = true)),

    Upload(Needs(setOf(DataKind.Backup), Charger.Backups, budgeted = true)),

    Copy(Needs(setOf(DataKind.Backup), Charger.Backups, budgeted = true)),

    /** Last, so its hours of work on a first pass never delay the rest. */
    Analysis(Needs(charger = Charger.Analysis, network = false, systemJob = true, restsOnSaver = true)),
}

/**
 * [mobile] empty means a few KB, fine on any network. A [systemJob] stage runs only in a scheduler
 * job, whether the app is open or not, so it keeps one pace: Samsung's process freezer stops long
 * work in an in-process WorkManager worker but leaves scheduler jobs alone. A [restsOnSaver] stage is
 * heavy enough that Battery Saver holds it at any battery level.
 */
data class Needs(
    val mobile: Set<DataKind> = emptySet(),
    val charger: Charger = Charger.None,
    val budgeted: Boolean = false,
    val network: Boolean = true,
    val systemJob: Boolean = false,
    val restsOnSaver: Boolean = false,
) {
    init {
        require(network || mobile.isEmpty()) { "Work on the phone uses no mobile data" }
    }
}

/** A metered network (a hotspot, metered Wi-Fi) counts as mobile data. */
enum class DataKind {
    Opened,

    /** Listing folders and reading the headers of the files found. */
    Check,

    Previews,

    Backup,
    ;

    companion object {
        val ON_MOBILE_BY_DEFAULT: Set<DataKind> = setOf(Opened, Check)
    }
}

enum class Charger {
    None,
    Previews,
    Backups,
    Analysis,
}

data class Rules(
    val paused: Boolean,
    val pausedUntil: Instant?,
    val onMobile: Set<DataKind>,
    val previewsWhileCharging: Boolean,
    val backupsWhileCharging: Boolean,
    val analysisWhileCharging: Boolean = true,
)

/** @property signedIn also true when no folder needs a sign-in. */
data class Conditions(
    val signedIn: Boolean,
    val online: Boolean,
    val metered: Boolean,
    val onCharger: Boolean,
    val storageLow: Boolean,
    val batteryLow: Boolean,
    val batterySaver: Boolean = false,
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
     * Battery Saver is on. It holds [Needs.restsOnSaver] stages at any level, and every stage once the
     * battery is low, as it raises Android's low-battery level to its own trigger, often well above 15%.
     */
    data object BatterySaver : Wait

    data object Offline : Wait

    data object Memory : Wait

    data object Hot : Wait

    data object Wifi : Wait

    data object Charger : Wait

    data class DailyLimit(val resetsAt: Instant) : Wait

    data object NeedsPassphrase : Wait

    /** Android may hold a [Needs.systemJob] job a while (30 minutes or more on some tablets). */
    data object SystemJob : Wait
}

fun Needs.mayUseMobile(rules: Rules): Boolean = rules.onMobile.containsAll(mobile)

/** Asked before each file too, so a pause, mobile data or unplugging stops work within one file. */
object Gate {
    /** Null when [needs] may run. Reasons are checked in the order the user acts on them. */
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
            conditions.batterySaver && (conditions.batteryLow || needs.restsOnSaver) -> Wait.BatterySaver
            conditions.batteryLow -> Wait.BatteryLow
            needs.network && !conditions.signedIn -> Wait.SignedOut
            needs.network && !conditions.online -> Wait.Offline
            needs.network && conditions.metered && !onMobile -> Wait.Wifi
            charger && !conditions.onCharger -> Wait.Charger
            needs.systemJob && !conditions.systemJob -> Wait.SystemJob
            needs.budgeted && conditions.budgetLeft <= 0 -> Wait.DailyLimit(conditions.budgetResetsAt)
            else -> null
        }
    }
}
