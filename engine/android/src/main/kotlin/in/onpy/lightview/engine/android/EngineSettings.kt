// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.budget.DailyLimit
import `in`.onpy.lightview.engine.library.CheckKind
import `in`.onpy.lightview.engine.pipeline.DataKind
import `in`.onpy.lightview.engine.sync.BackupEvery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Kept outside the catalog, which is rebuildable and must never hold the only copy
 * of something the user chose.
 *
 * @property dailyLimit limit on data background work uses per local day (reading originals,
 *   copies of kept data to and from Drive), or none; opening an item is never limited.
 * @property onMobile the kinds of work that may use a metered network (mobile data, a
 *   hotspot); the rest waits for Wi-Fi. Syncing choices has no kind and always may.
 * @property mastersWhileChargingOnly download master previews in the background only
 *   while charging. Opened items are not affected.
 * @property backupsWhileChargingOnly copy kept data to and from Drive's app data (sync's
 *   copies) only while charging. Choices sync, a few kilobytes, is not affected.
 * @property previewScope which items get a master preview without being opened.
 * @property downloadsPaused the user paused background downloads, metadata and master
 *   previews alike (from a notification or the app). Opening an item still reads it.
 * @property pausedUntil when a timed pause ends by itself; null while not paused, or
 *   paused until the user resumes.
 * @property workInForeground when the app is exempt from battery optimisation, background
 *   passes run as a foreground service with their notification: longer than a job's
 *   ten minutes, and not stopped by OEM battery managers.
 * @property originalCacheBytes space for originals viewed or zoomed into; 0 keeps only
 *   the one being viewed.
 * @property groupByDate the timeline groups photos under day and month headings (by
 *   day while tiles are large, by month as they shrink); off, one unbroken grid.
 * @property timelineColumns the timeline's columns as last pinched; null for the
 *   default at the screen's width.
 * @property ignoredHealth checks the user chose not to be alerted about; the Background
 *   page still lists them.
 * @property syncBackup what this device copies to Drive's app data beside its choices while
 *   sync is on: nothing more ([BackupLevel.Data]), photo details, or details and previews.
 * @property backupEvery how often a dated copy of the library is saved to Drive while sync is on.
 * @property analysisWhileChargingOnly smart features analyse photos only while charging.
 * @property whosWhoClosed the user closed People's Who's who? card for good.
 * @property recentPeople the people last picked in People's picker, latest first: its Recent
 *   row. Per device, never synced or backed up.
 * @property licencesAccepted the smart features whose model licence the user accepted on
 *   this phone (`Component.id`); per device, never synced or backed up.
 */
data class EngineSettings(
    val dailyLimit: DailyLimit = DailyLimit.OneGb,
    val onMobile: Set<DataKind> = DataKind.ON_MOBILE_BY_DEFAULT,
    val mastersWhileChargingOnly: Boolean = false,
    val backupsWhileChargingOnly: Boolean = false,
    val previewScope: PreviewScope = PreviewScope.All,
    val downloadsPaused: Boolean = false,
    val pausedUntil: Instant? = null,
    val workInForeground: Boolean = true,
    val originalCacheBytes: Long = 1_000_000_000,
    val groupByDate: Boolean = true,
    val timelineColumns: Int? = null,
    val ignoredHealth: Set<CheckKind> = emptySet(),
    val syncBackup: BackupLevel = BackupLevel.Data,
    val backupEvery: BackupEvery = BackupEvery.Daily,
    val analysisWhileChargingOnly: Boolean = true,
    val whosWhoClosed: Boolean = false,
    val recentPeople: List<String> = emptyList(),
    val licencesAccepted: Set<String> = emptySet(),
) {
    init {
        require(pausedUntil == null || downloadsPaused) { "Only a pause can end" }
        require(timelineColumns == null || timelineColumns > 0) { "Columns must be positive" }
        require(originalCacheBytes >= 0) { "The original cache cannot be negative" }
    }
}

enum class PreviewScope {
    All,

    LastYear,

    Opened,
    ;

    /** Wall clock read as UTC, as `local_date_time` stores it. */
    fun since(now: LocalDateTime): Long =
        when (this) {
            All -> Long.MIN_VALUE
            LastYear -> now.minusMonths(12).toInstant(ZoneOffset.UTC).toEpochMilli()
            Opened -> Long.MAX_VALUE
        }
}

private val Context.settingsDataStore by preferencesDataStore(name = "engine_settings")

internal class SettingsStore(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.settingsDataStore)

    val settings: Flow<EngineSettings> = store.data.map(::fromPreferences)

    suspend fun current(): EngineSettings = settings.first()

    suspend fun update(transform: (EngineSettings) -> EngineSettings): EngineSettings {
        lateinit var updated: EngineSettings
        store.edit { prefs ->
            updated = transform(fromPreferences(prefs))
            prefs[DAILY_LIMIT] = updated.dailyLimit.name
            prefs[ON_MOBILE] = updated.onMobile.map { it.name }.toSet()
            prefs.remove(MOBILE_DATA)
            prefs[MASTERS_WHILE_CHARGING_ONLY] = updated.mastersWhileChargingOnly
            prefs[BACKUPS_WHILE_CHARGING_ONLY] = updated.backupsWhileChargingOnly
            prefs[PREVIEW_SCOPE] = updated.previewScope.name
            prefs[DOWNLOADS_PAUSED] = updated.downloadsPaused
            updated.pausedUntil?.let { prefs[PAUSED_UNTIL] = it.toEpochMilli() } ?: prefs.remove(PAUSED_UNTIL)
            prefs[WORK_IN_FOREGROUND] = updated.workInForeground
            prefs[ORIGINAL_CACHE] = updated.originalCacheBytes
            prefs[GROUP_BY_DATE] = updated.groupByDate
            updated.timelineColumns?.let { prefs[TIMELINE_COLUMNS] = it } ?: prefs.remove(TIMELINE_COLUMNS)
            prefs[IGNORED_HEALTH] = updated.ignoredHealth.map { it.name }.toSet()
            prefs[SYNC_BACKUP] = updated.syncBackup.wire
            prefs[BACKUP_EVERY] = updated.backupEvery.name
            prefs[ANALYSIS_WHILE_CHARGING_ONLY] = updated.analysisWhileChargingOnly
            prefs[WHOS_WHO_CLOSED] = updated.whosWhoClosed
            prefs[RECENT_PEOPLE] = updated.recentPeople.joinToString("\n")
            prefs[LICENCES_ACCEPTED] = updated.licencesAccepted
        }
        return updated
    }

    private fun fromPreferences(prefs: Preferences): EngineSettings {
        val defaults = EngineSettings()
        val paused = prefs[DOWNLOADS_PAUSED] ?: defaults.downloadsPaused
        return EngineSettings(
            // Reading never throws: a stored value the model would refuse falls back to its default.
            dailyLimit =
                prefs[DAILY_LIMIT]?.let { name -> DailyLimit.entries.firstOrNull { it.name == name } }
                    ?: defaults.dailyLimit,
            onMobile =
                prefs[ON_MOBILE]?.mapNotNullTo(
                    mutableSetOf(),
                ) { name -> DataKind.entries.firstOrNull { it.name == name } }
                    ?: prefs[MOBILE_DATA]?.let(::fromMobileData)
                    ?: defaults.onMobile,
            mastersWhileChargingOnly = prefs[MASTERS_WHILE_CHARGING_ONLY] ?: defaults.mastersWhileChargingOnly,
            backupsWhileChargingOnly = prefs[BACKUPS_WHILE_CHARGING_ONLY] ?: defaults.backupsWhileChargingOnly,
            previewScope =
                prefs[PREVIEW_SCOPE]?.let { name -> PreviewScope.entries.firstOrNull { it.name == name } }
                    ?: defaults.previewScope,
            downloadsPaused = paused,
            pausedUntil = prefs[PAUSED_UNTIL]?.takeIf { paused }?.let(Instant::ofEpochMilli),
            workInForeground = prefs[WORK_IN_FOREGROUND] ?: defaults.workInForeground,
            originalCacheBytes = prefs[ORIGINAL_CACHE]?.takeIf { it >= 0 } ?: defaults.originalCacheBytes,
            groupByDate = prefs[GROUP_BY_DATE] ?: defaults.groupByDate,
            timelineColumns = prefs[TIMELINE_COLUMNS]?.takeIf { it > 0 },
            ignoredHealth =
                prefs[IGNORED_HEALTH]
                    .orEmpty()
                    .mapNotNull { name ->
                        CheckKind.entries.firstOrNull { it.name == name }
                    }.toSet(),
            syncBackup = prefs[SYNC_BACKUP]?.let(BackupLevel::parse) ?: defaults.syncBackup,
            backupEvery = BackupEvery.entries.firstOrNull { it.name == prefs[BACKUP_EVERY] } ?: defaults.backupEvery,
            analysisWhileChargingOnly = prefs[ANALYSIS_WHILE_CHARGING_ONLY] ?: defaults.analysisWhileChargingOnly,
            whosWhoClosed = prefs[WHOS_WHO_CLOSED] ?: defaults.whosWhoClosed,
            recentPeople = prefs[RECENT_PEOPLE]?.split('\n')?.filter { it.isNotEmpty() } ?: defaults.recentPeople,
            licencesAccepted = prefs[LICENCES_ACCEPTED] ?: defaults.licencesAccepted,
        )
    }

    /** The single mobile-data choice before per-kind switches; an unknown value gives the defaults. */
    private fun fromMobileData(name: String): Set<DataKind> =
        when (name) {
            "Never" -> emptySet()
            "Everything" -> DataKind.entries.toSet()
            else -> DataKind.ON_MOBILE_BY_DEFAULT
        }

    private companion object {
        val DAILY_LIMIT = stringPreferencesKey("daily_limit")
        val ON_MOBILE = stringSetPreferencesKey("on_mobile")

        /** Read once in place of [ON_MOBILE] when that is not yet written; removed on the next write. */
        val MOBILE_DATA = stringPreferencesKey("mobile_data")
        val PREVIEW_SCOPE = stringPreferencesKey("preview_scope")
        val PAUSED_UNTIL = longPreferencesKey("paused_until")
        val WORK_IN_FOREGROUND = booleanPreferencesKey("work_in_foreground")
        val ORIGINAL_CACHE = longPreferencesKey("original_cache_bytes")
        val MASTERS_WHILE_CHARGING_ONLY = booleanPreferencesKey("masters_while_charging_only")
        val BACKUPS_WHILE_CHARGING_ONLY = booleanPreferencesKey("backups_while_charging_only")
        val DOWNLOADS_PAUSED = booleanPreferencesKey("downloads_paused")
        val GROUP_BY_DATE = booleanPreferencesKey("group_by_date")
        val TIMELINE_COLUMNS = intPreferencesKey("timeline_columns")
        val IGNORED_HEALTH = stringSetPreferencesKey("ignored_health")
        val SYNC_BACKUP = stringPreferencesKey("sync_backup")
        val BACKUP_EVERY = stringPreferencesKey("backup_every")
        val ANALYSIS_WHILE_CHARGING_ONLY = booleanPreferencesKey("analysis_while_charging_only")
        val WHOS_WHO_CLOSED = booleanPreferencesKey("whos_who_closed")

        /** Joined by newlines, which person IDs never hold, to keep their order. */
        val RECENT_PEOPLE = stringPreferencesKey("recent_people")
        val LICENCES_ACCEPTED = stringSetPreferencesKey("licences_accepted")
    }
}
