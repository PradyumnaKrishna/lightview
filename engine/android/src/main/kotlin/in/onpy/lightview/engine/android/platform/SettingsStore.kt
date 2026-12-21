// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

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
import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.library.previews.PreviewScope
import `in`.onpy.lightview.engine.smart.SmartPreferences
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.source.budget.DailyLimit
import `in`.onpy.lightview.engine.system.health.CheckKind
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.system.settings.PrefsStore
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

internal class SettingsStore(private val store: DataStore<Preferences>) : PrefsStore {
    constructor(context: Context) : this(context.settingsDataStore)

    override fun load(): EngineSettings = runBlocking { fromPreferences(store.data.first()) }

    override suspend fun update(transform: (EngineSettings) -> EngineSettings): EngineSettings {
        lateinit var updated: EngineSettings
        store.edit { prefs ->
            updated = transform(fromPreferences(prefs))
            prefs[DAILY_LIMIT] = updated.dailyLimit.name
            prefs[ON_MOBILE] = updated.work.onMobile.mapTo(mutableSetOf()) { it.key }
            prefs[MASTERS_WHILE_CHARGING_ONLY] = updated.work.mastersWhileChargingOnly
            prefs[BACKUPS_WHILE_CHARGING_ONLY] = updated.work.backupsWhileChargingOnly
            prefs[PREVIEW_SCOPE] = updated.previewScope.name
            prefs[DOWNLOADS_PAUSED] = updated.work.downloadsPaused
            updated.work.pausedUntil?.let { prefs[PAUSED_UNTIL] = it.toEpochMilli() } ?: prefs.remove(PAUSED_UNTIL)
            prefs[ORIGINAL_CACHE] = updated.originalCacheBytes
            prefs[GROUP_BY_DATE] = updated.groupByDate
            updated.timelineColumns?.let { prefs[TIMELINE_COLUMNS] = it } ?: prefs.remove(TIMELINE_COLUMNS)
            prefs[IGNORED_HEALTH] = updated.ignoredHealth.map { it.name }.toSet()
            prefs[SYNC_BACKUP] = updated.syncBackup.wire
            prefs[ANALYSIS_WHILE_CHARGING_ONLY] = updated.work.analysisWhileChargingOnly
            prefs[LICENCES_ACCEPTED] = updated.smart.licencesAccepted
            prefs[PEOPLE_MODE] = updated.smart.peopleMode.name
        }
        return updated
    }

    private fun fromPreferences(prefs: Preferences): EngineSettings {
        val defaults = EngineSettings()
        val work = defaults.work
        val smart = defaults.smart
        val paused = prefs[DOWNLOADS_PAUSED] ?: work.downloadsPaused
        return EngineSettings(
            work =
                WorkPreferences(
                    onMobile = prefs[ON_MOBILE]?.mapNotNullTo(mutableSetOf(), MobileData::stored) ?: work.onMobile,
                    mastersWhileChargingOnly = prefs[MASTERS_WHILE_CHARGING_ONLY] ?: work.mastersWhileChargingOnly,
                    backupsWhileChargingOnly = prefs[BACKUPS_WHILE_CHARGING_ONLY] ?: work.backupsWhileChargingOnly,
                    analysisWhileChargingOnly = prefs[ANALYSIS_WHILE_CHARGING_ONLY] ?: work.analysisWhileChargingOnly,
                    downloadsPaused = paused,
                    pausedUntil = prefs[PAUSED_UNTIL]?.takeIf { paused }?.let(Instant::ofEpochMilli),
                ),
            dailyLimit =
                prefs[DAILY_LIMIT]?.let { name -> DailyLimit.entries.firstOrNull { it.name == name } }
                    ?: defaults.dailyLimit,
            previewScope =
                prefs[PREVIEW_SCOPE]?.let { name -> PreviewScope.entries.firstOrNull { it.name == name } }
                    ?: defaults.previewScope,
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
            smart =
                SmartPreferences(
                    licencesAccepted = prefs[LICENCES_ACCEPTED] ?: smart.licencesAccepted,
                    peopleMode = PeopleMode.entries.firstOrNull { it.name == prefs[PEOPLE_MODE] } ?: smart.peopleMode,
                ),
        )
    }

    private companion object {
        val DAILY_LIMIT = stringPreferencesKey("daily_limit")
        val ON_MOBILE = stringSetPreferencesKey("on_mobile")
        val PREVIEW_SCOPE = stringPreferencesKey("preview_scope")
        val PAUSED_UNTIL = longPreferencesKey("paused_until")
        val ORIGINAL_CACHE = longPreferencesKey("original_cache_bytes")
        val MASTERS_WHILE_CHARGING_ONLY = booleanPreferencesKey("masters_while_charging_only")
        val BACKUPS_WHILE_CHARGING_ONLY = booleanPreferencesKey("backups_while_charging_only")
        val DOWNLOADS_PAUSED = booleanPreferencesKey("downloads_paused")
        val GROUP_BY_DATE = booleanPreferencesKey("group_by_date")
        val TIMELINE_COLUMNS = intPreferencesKey("timeline_columns")
        val IGNORED_HEALTH = stringSetPreferencesKey("ignored_health")
        val SYNC_BACKUP = stringPreferencesKey("sync_backup")
        val ANALYSIS_WHILE_CHARGING_ONLY = booleanPreferencesKey("analysis_while_charging_only")

        val LICENCES_ACCEPTED = stringSetPreferencesKey("licences_accepted")
        val PEOPLE_MODE = stringPreferencesKey("people_mode")
    }
}
