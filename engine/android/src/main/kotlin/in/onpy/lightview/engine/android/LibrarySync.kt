// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import android.os.Build
import androidx.work.WorkManager
import `in`.onpy.lightview.engine.android.work.SyncWork
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.sync.AppData
import `in`.onpy.lightview.engine.sync.ChoiceSync
import `in`.onpy.lightview.engine.sync.DataKey
import `in`.onpy.lightview.engine.sync.Joined
import `in`.onpy.lightview.engine.sync.joinLibrary
import `in`.onpy.lightview.engine.user.UserData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Keeps the user's choices the same on every device of the library, through Light View's
 * hidden folder in Drive ([ChoiceSync]). It is on while this
 * device keeps the library's data key (under the Keystore): [turnOn] joins or starts the
 * library's data, [turnOff] forgets the key and leaves the data on Drive.
 *
 * Runs in background work ([SyncWork]): soon after each change of choices, and every few
 * hours to pick up other devices' changes. Failures never stop browsing; they show in
 * [status].
 *
 * @param appData Drive's app data, over the `drive.appdata` token only.
 */
class LibrarySync internal constructor(
    context: Context,
    private val appData: AppData,
    private val user: UserData,
    private val keys: BackupKeys,
    private val store: SecretStore,
    private val workManager: WorkManager,
    private val clock: Clock,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val running = Mutex()
    private val state = MutableStateFlow(load())

    /** Whether sync is on, when it last finished, and what stopped the last run, if anything did. */
    val status: StateFlow<SyncStatus> = state.asStateFlow()

    /**
     * Joins this device to the library's data on Drive, or starts it, then syncs. Needs the
     * user's leave for the hidden folder first ([DriveAccess.allowAppData]). A device that
     * keeps the passphrase key with the keyring's salt needs no [passphrase].
     */
    suspend fun turnOn(passphrase: String?): TurnOn =
        withContext(Dispatchers.IO) {
            val joined =
                try {
                    joinLibrary(appData, keys.kept(), passphrase)
                } catch (e: SourceException) {
                    return@withContext TurnOn.Failed(e.error)
                }
            when (joined) {
                is Joined.Ready -> {
                    store.save(joined.key.encode())
                    // Backups to a file encrypt with the same passphrase from now on.
                    if (!keys.hasPassphrase() && passphrase != null) keys.setPassphrase(passphrase)
                    SyncWork.schedule(workManager)
                    state.value = state.value.copy(on = true)
                    syncNow()
                    TurnOn.Done(created = joined.created)
                }

                is Joined.NeedsPassphrase -> {
                    TurnOn.NeedsPassphrase(joined.libraryExists)
                }

                Joined.WrongPassphrase -> {
                    TurnOn.WrongPassphrase
                }

                is Joined.Invalid -> {
                    TurnOn.Refused(joined.reason)
                }
            }
        }

    /** Stops syncing here: forgets the key; the data on Drive and this device's choices stay. */
    fun turnOff() {
        store.delete()
        SyncWork.cancel(workManager)
        state.value = state.value.copy(on = false, problem = null)
        save()
    }

    /** Syncs now when on; at most one run at a time, a second caller waits for the first. */
    suspend fun syncNow(): SyncStatus =
        withContext(Dispatchers.IO) {
            running.withLock {
                val key = store.load()?.let(DataKey::decode) ?: return@withLock state.value.copy(on = false)
                state.value =
                    try {
                        val report = ChoiceSync(appData, key, user, Build.MODEL.orEmpty(), clock).run()
                        SyncStatus(on = true, lastSynced = clock.instant(), problem = report.problem())
                    } catch (e: SourceException) {
                        state.value.copy(on = true, problem = SyncProblem.Unreachable(e.error))
                    }
                save()
                state.value
            }
        }

    fun requestSoon() {
        if (store.load() != null) SyncWork.soon(workManager)
    }

    /** Every device of the library, as each last said; empty when Drive can't be reached. */
    suspend fun devices(): List<SyncDevice> =
        withContext(Dispatchers.IO) {
            val own = user.syncState().stream
            try {
                appData
                    .list()
                    .filter { it.name.startsWith(ChoiceSync.DEVICE_PREFIX) }
                    .mapNotNull { file -> deviceOf(appData.read(file.id), own) }
                    .sortedByDescending { it.lastSeen }
            } catch (_: SourceException) {
                emptyList()
            }
        }

    private fun deviceOf(bytes: ByteArray, own: String): SyncDevice? =
        try {
            val o = JSONObject(String(bytes))
            SyncDevice(
                o.getString("name"),
                Instant.parse(o.getString("lastSeen")),
                thisDevice =
                    o.getString("device") == own,
            )
        } catch (_: JSONException) {
            null
        } catch (_: DateTimeParseException) {
            null
        }

    private fun ChoiceSync.Report.problem(): SyncProblem? =
        when {
            otherKey > 0 -> SyncProblem.KeyChanged
            damaged > 0 -> SyncProblem.Damaged(damaged)
            else -> null
        }

    private fun load() =
        SyncStatus(
            on = store.load() != null,
            lastSynced = prefs.getLong(LAST_SYNCED, 0).takeIf { it > 0 }?.let(Instant::ofEpochMilli),
            problem = null,
        )

    private fun save() {
        prefs.edit().putLong(LAST_SYNCED, state.value.lastSynced?.toEpochMilli() ?: 0).apply()
    }

    private companion object {
        const val PREFS = "library_sync"
        const val LAST_SYNCED = "last_synced"
    }
}

/** Whether sync is [on], when it last finished ([lastSynced]), and what went wrong in the last run. */
data class SyncStatus(val on: Boolean, val lastSynced: Instant?, val problem: SyncProblem?)

/** Why the last sync did not finish cleanly. */
sealed interface SyncProblem {
    /** Drive could not be reached or refused: [error] says why (signed out, offline, no space). */
    data class Unreachable(val error: SourceError) : SyncProblem

    /** Another device replaced the library's key (a device was removed): enter the passphrase again. */
    data object KeyChanged : SyncProblem

    /** [files] files on Drive were damaged or altered, and were left out. */
    data class Damaged(val files: Int) : SyncProblem
}

sealed interface TurnOn {
    /** On; [created] when this device started the library's data on Drive. */
    data class Done(val created: Boolean) : TurnOn

    /** The library's passphrase is needed ([libraryExists]), or one must be set first to start it. */
    data class NeedsPassphrase(val libraryExists: Boolean) : TurnOn

    data object WrongPassphrase : TurnOn

    /** The data on Drive was made by a newer app, or is damaged: [reason] says. */
    data class Refused(val reason: String) : TurnOn

    data class Failed(val error: SourceError) : TurnOn
}

/** A device of the library: its model, when it last synced, and whether it is this one. */
data class SyncDevice(val name: String, val lastSeen: Instant, val thisDevice: Boolean)
