// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

import java.time.Instant

/**
 * The stages of background work, in the order the pipeline takes them, each with what its
 * work needs from the phone ([needs]); [Gate] judges those needs against the user's rules
 * and the phone's state.
 *
 * Choices come first: they are a few KB and bring what tells the later stages what Drive
 * already carries. Fetch comes before Details and Previews, so bytes another device
 * already uploaded are taken from Drive instead of read again from originals. Local work
 * follows Details so tiles appear; Upload comes after everything that makes kept data.
 */
enum class StageId(val needs: Needs) {
    /**
     * The library's keys: turning sync on, the head key epoch taken, and the user's key
     * intents (Remove device, a new recovery key) published as epochs.
     */
    Keys(Needs(Network.Light)),

    /** The user's choices in and out; not counted against the daily limit. */
    Choices(Needs(Network.Light)),

    /** Listing the library's folders. */
    Walk(Needs(Network.Bulk)),

    /** Kept data other devices put in Drive. Never waits for the charger. */
    Fetch(Needs(Network.Bulk, budgeted = true)),

    /** Details read from originals. */
    Details(Needs(Network.Bulk, budgeted = true)),

    /** Places, thumbnails, gone files: on the phone alone. */
    Local(Needs(Network.None)),

    /** Previews made from originals. */
    Previews(Needs(Network.Bulk, Charger.Previews, budgeted = true)),

    /** This device's kept data sent to Drive. */
    Upload(Needs(Network.Bulk, Charger.Backups, budgeted = true)),

    /** A dated copy of this device's library in Drive (the automatic backup), then what it lets go. */
    Copy(Needs(Network.Bulk, Charger.Backups, budgeted = true)),
}

/**
 * What a stage's work needs to run: a [network] of a kind, the charger when the user's
 * [charger] switch says so, and room under the daily limit when [budgeted].
 */
data class Needs(val network: Network, val charger: Charger = Charger.None, val budgeted: Boolean = false)

/** The kind of network a stage uses. */
enum class Network {
    /** None: the work is on the phone. */
    None,

    /** A few KB at a time: any network, unless Mobile data is Never. */
    Light,

    /** Bulk transfers: Wi-Fi, unless Mobile data is Everything. */
    Bulk,
}

enum class Charger {
    None,

    /** Previews only while charging. */
    Previews,

    /** Backups only while charging. */
    Backups,
}

/**
 * The user's settings as the gate reads them.
 *
 * @property paused background work is paused, until [pausedUntil] or until resumed.
 * @property lightOnMobile light transfers may use mobile data (Mobile data is not Never).
 * @property bulkOnMobile bulk transfers may use mobile data (Mobile data is Everything).
 */
data class Rules(
    val paused: Boolean,
    val pausedUntil: Instant?,
    val lightOnMobile: Boolean,
    val bulkOnMobile: Boolean,
    val previewsWhileCharging: Boolean,
    val backupsWhileCharging: Boolean,
)

/**
 * The phone's state when the gate is asked.
 *
 * @property signedIn the library's sources and Drive can be read: signed in, or no folder needs it.
 * @property metered the network is metered (mobile data, or a hotspot).
 * @property storageLow storage is below the floor background work keeps free.
 * @property batteryLow the battery is low and not on power, as Android judges it.
 * @property budgetLeft bytes left today under the daily limit; [budgetResetsAt] when the next day starts.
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

    data object Wifi : Wait

    data object Charger : Wait

    /** Today's data limit is reached; it resets at [resetsAt]. */
    data class DailyLimit(val resetsAt: Instant) : Wait

    data object NeedsPassphrase : Wait
}

/** Asked before each file too, so a pause, mobile data or unplugging stops work within one file. */
object Gate {
    /**
     * What work with [needs] waits for under [rules] and [conditions], or null when it may
     * run. A pause and a low battery hold every stage, local work too. Reasons are in the
     * order the user acts on them: a pause, storage, the battery, the sign-in, a network,
     * the charger, then the limit.
     */
    fun waitFor(needs: Needs, conditions: Conditions, rules: Rules): Wait? {
        val network = needs.network != Network.None
        val onMobile =
            when (needs.network) {
                Network.None -> true
                Network.Light -> rules.lightOnMobile
                Network.Bulk -> rules.bulkOnMobile
            }
        val charger =
            when (needs.charger) {
                Charger.None -> false
                Charger.Previews -> rules.previewsWhileCharging
                Charger.Backups -> rules.backupsWhileCharging
            }
        return when {
            rules.paused -> Wait.Paused(rules.pausedUntil)
            conditions.storageLow -> Wait.StorageLow
            conditions.batteryLow -> Wait.BatteryLow
            network && !conditions.signedIn -> Wait.SignedOut
            network && !conditions.online -> Wait.Offline
            network && conditions.metered && !onMobile -> Wait.Wifi
            charger && !conditions.onCharger -> Wait.Charger
            needs.budgeted && conditions.budgetLeft <= 0 -> Wait.DailyLimit(conditions.budgetResetsAt)
            else -> null
        }
    }
}
