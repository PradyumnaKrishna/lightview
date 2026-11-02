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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * User choices that govern downloading and indexing, plus the app lock.
 *
 * Kept outside the catalog, which is rebuildable and must never hold the only copy
 * of something the user chose.
 *
 * @property dailyBudgetBytes limit on bytes read from originals per local day, by
 *   background work and on-screen prefetching; opening an item is never limited.
 * @property mobileData what may download over a metered network.
 * @property mastersWhileChargingOnly download master previews in the background only
 *   while charging. Items on screen and opened items are not affected.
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
 * @property appLock the app asks for the device credential when it opens and after
 *   it has been in the background for a while. Off by default.
 * @property groupByDate the timeline groups photos under day and month headings (by
 *   day while tiles are large, by month as they shrink); off, one unbroken grid.
 * @property timelineColumns the timeline's columns as last pinched; null for the
 *   default at the screen's width.
 * @property ignoredHealth checks the user chose not to be alerted about; the Background
 *   page still lists them.
 */
data class EngineSettings(
    val dailyBudgetBytes: Long = 10_000_000_000,
    val mobileData: MobileData = MobileData.OpenedOnly,
    val mastersWhileChargingOnly: Boolean = true,
    val previewScope: PreviewScope = PreviewScope.All,
    val downloadsPaused: Boolean = false,
    val pausedUntil: Instant? = null,
    val workInForeground: Boolean = true,
    val originalCacheBytes: Long = 1_000_000_000,
    val appLock: Boolean = false,
    val groupByDate: Boolean = true,
    val timelineColumns: Int? = null,
    val ignoredHealth: Set<HealthKind> = emptySet(),
) {
    init {
        require(dailyBudgetBytes > 0) { "Daily budget must be positive" }
        require(pausedUntil == null || downloadsPaused) { "Only a pause can end" }
        require(timelineColumns == null || timelineColumns > 0) { "Columns must be positive" }
    }

    /** Background work waits for an unmetered network. */
    val backgroundNeedsUnmetered: Boolean get() = mobileData != MobileData.Everything
}

/** What may download over a metered (mobile) network. */
enum class MobileData {
    /** Nothing: opening an item that needs a download waits for Wi-Fi too. */
    Never,

    /** Only items the user opens; background work and on-screen prefetching wait for Wi-Fi. */
    OpenedOnly,

    /** Everything, within the daily limit. */
    Everything,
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
            prefs[DAILY_BUDGET] = updated.dailyBudgetBytes
            prefs[MOBILE_DATA] = updated.mobileData.name
            prefs.remove(WIFI_ONLY)
            prefs[MASTERS_WHILE_CHARGING_ONLY] = updated.mastersWhileChargingOnly
            prefs[PREVIEW_SCOPE] = updated.previewScope.name
            prefs[DOWNLOADS_PAUSED] = updated.downloadsPaused
            prefs.remove(PREVIEWS_PAUSED)
            updated.pausedUntil?.let { prefs[PAUSED_UNTIL] = it.toEpochMilli() } ?: prefs.remove(PAUSED_UNTIL)
            prefs[WORK_IN_FOREGROUND] = updated.workInForeground
            prefs[ORIGINAL_CACHE] = updated.originalCacheBytes
            prefs[APP_LOCK] = updated.appLock
            prefs[GROUP_BY_DATE] = updated.groupByDate
            updated.timelineColumns?.let { prefs[TIMELINE_COLUMNS] = it } ?: prefs.remove(TIMELINE_COLUMNS)
            prefs[IGNORED_HEALTH] = updated.ignoredHealth.map { it.name }.toSet()
        }
        return updated
    }

    private fun fromPreferences(prefs: Preferences): EngineSettings {
        val defaults = EngineSettings()
        val paused = prefs[DOWNLOADS_PAUSED] ?: prefs[PREVIEWS_PAUSED] ?: defaults.downloadsPaused
        return EngineSettings(
            dailyBudgetBytes = prefs[DAILY_BUDGET] ?: defaults.dailyBudgetBytes,
            mobileData =
                prefs[MOBILE_DATA]?.let { name -> MobileData.entries.firstOrNull { it.name == name } }
                    // Before 0.1.2 a Wi-Fi-only switch: off meant everything could use mobile data.
                    ?: prefs[WIFI_ONLY]?.let { if (it) MobileData.OpenedOnly else MobileData.Everything }
                    ?: defaults.mobileData,
            mastersWhileChargingOnly = prefs[MASTERS_WHILE_CHARGING_ONLY] ?: defaults.mastersWhileChargingOnly,
            previewScope =
                prefs[PREVIEW_SCOPE]?.let { name -> PreviewScope.entries.firstOrNull { it.name == name } }
                    ?: defaults.previewScope,
            // Before 0.1.1 the pause covered previews only, under PREVIEWS_PAUSED.
            downloadsPaused = paused,
            pausedUntil = prefs[PAUSED_UNTIL]?.takeIf { paused }?.let(Instant::ofEpochMilli),
            workInForeground = prefs[WORK_IN_FOREGROUND] ?: defaults.workInForeground,
            originalCacheBytes = prefs[ORIGINAL_CACHE] ?: defaults.originalCacheBytes,
            appLock = prefs[APP_LOCK] ?: defaults.appLock,
            groupByDate = prefs[GROUP_BY_DATE] ?: defaults.groupByDate,
            timelineColumns = prefs[TIMELINE_COLUMNS]?.takeIf { it > 0 },
            ignoredHealth =
                prefs[IGNORED_HEALTH]
                    .orEmpty()
                    .mapNotNull { name ->
                        HealthKind.entries.firstOrNull { it.name == name }
                    }.toSet(),
        )
    }

    private companion object {
        val DAILY_BUDGET = longPreferencesKey("daily_budget_bytes")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val MOBILE_DATA = stringPreferencesKey("mobile_data")
        val PREVIEW_SCOPE = stringPreferencesKey("preview_scope")
        val PAUSED_UNTIL = longPreferencesKey("paused_until")
        val WORK_IN_FOREGROUND = booleanPreferencesKey("work_in_foreground")
        val ORIGINAL_CACHE = longPreferencesKey("original_cache_bytes")
        val MASTERS_WHILE_CHARGING_ONLY = booleanPreferencesKey("masters_while_charging_only")
        val DOWNLOADS_PAUSED = booleanPreferencesKey("downloads_paused")
        val PREVIEWS_PAUSED = booleanPreferencesKey("previews_paused")
        val APP_LOCK = booleanPreferencesKey("app_lock")
        val GROUP_BY_DATE = booleanPreferencesKey("group_by_date")
        val TIMELINE_COLUMNS = intPreferencesKey("timeline_columns")
        val IGNORED_HEALTH = stringSetPreferencesKey("ignored_health")
    }
}
