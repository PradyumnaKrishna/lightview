// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.budget.DailyLimit
import `in`.onpy.lightview.engine.library.CheckKind
import `in`.onpy.lightview.engine.ml.PeopleMode
import `in`.onpy.lightview.engine.pipeline.DataKind
import `in`.onpy.lightview.engine.settings.EngineSettings
import `in`.onpy.lightview.engine.settings.PreviewScope
import `in`.onpy.lightview.engine.sync.BackupEvery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.Instant

// A damaged file would fail every start, so it falls back to the defaults instead.
private val Context.settingsDataStore by preferencesDataStore(
    name = "engine_settings",
    corruptionHandler =
        ReplaceFileCorruptionHandler {
            EngineLog.error("settings unreadable; replaced with the defaults", it)
            emptyPreferences()
        },
)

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
            prefs[LICENCES_ACCEPTED] = updated.licencesAccepted
            prefs[PEOPLE_MODE] = updated.peopleMode.name
        }
        return updated
    }

    private fun fromPreferences(prefs: Preferences): EngineSettings {
        val defaults = EngineSettings()
        val paused = prefs[DOWNLOADS_PAUSED] ?: defaults.downloadsPaused
        return EngineSettings(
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
            licencesAccepted = prefs[LICENCES_ACCEPTED] ?: defaults.licencesAccepted,
            peopleMode = PeopleMode.entries.firstOrNull { it.name == prefs[PEOPLE_MODE] } ?: defaults.peopleMode,
        )
    }

    // Settings written before per-kind switches.
    private fun fromMobileData(name: String): Set<DataKind> =
        when (name) {
            "Never" -> emptySet()
            "Everything" -> DataKind.entries.toSet()
            else -> DataKind.ON_MOBILE_BY_DEFAULT
        }

    private companion object {
        val DAILY_LIMIT = stringPreferencesKey("daily_limit")
        val ON_MOBILE = stringSetPreferencesKey("on_mobile")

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

        val LICENCES_ACCEPTED = stringSetPreferencesKey("licences_accepted")
        val PEOPLE_MODE = stringPreferencesKey("people_mode")
    }
}
