// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * User choices that govern background indexing, plus the app lock.
 *
 * Kept outside the catalog, which is rebuildable and must never hold the only copy
 * of something the user chose.
 *
 * @property dailyBudgetBytes limit on bytes read from originals per local day.
 * @property wifiOnly run the daily index only on unmetered networks.
 * @property mastersWhileChargingOnly download master previews in the background only
 *   while charging. Items on screen and opened items are not affected.
 * @property downloadsPaused the user paused background downloads, metadata and master
 *   previews alike (from a notification or the app), until they resume them. Opening
 *   an item still reads it.
 * @property appLock the app asks for the device credential when it opens and after
 *   it has been in the background for a while. Off by default.
 */
data class EngineSettings(
    val dailyBudgetBytes: Long = 10_000_000_000,
    val wifiOnly: Boolean = true,
    val mastersWhileChargingOnly: Boolean = true,
    val downloadsPaused: Boolean = false,
    val appLock: Boolean = false,
) {
    init {
        require(dailyBudgetBytes > 0) { "Daily budget must be positive" }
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
            prefs[WIFI_ONLY] = updated.wifiOnly
            prefs[MASTERS_WHILE_CHARGING_ONLY] = updated.mastersWhileChargingOnly
            prefs[DOWNLOADS_PAUSED] = updated.downloadsPaused
            prefs.remove(PREVIEWS_PAUSED)
            prefs[APP_LOCK] = updated.appLock
        }
        return updated
    }

    private fun fromPreferences(prefs: Preferences): EngineSettings {
        val defaults = EngineSettings()
        return EngineSettings(
            dailyBudgetBytes = prefs[DAILY_BUDGET] ?: defaults.dailyBudgetBytes,
            wifiOnly = prefs[WIFI_ONLY] ?: defaults.wifiOnly,
            mastersWhileChargingOnly = prefs[MASTERS_WHILE_CHARGING_ONLY] ?: defaults.mastersWhileChargingOnly,
            // Before 0.1.1 the pause covered previews only, under PREVIEWS_PAUSED.
            downloadsPaused = prefs[DOWNLOADS_PAUSED] ?: prefs[PREVIEWS_PAUSED] ?: defaults.downloadsPaused,
            appLock = prefs[APP_LOCK] ?: defaults.appLock,
        )
    }

    private companion object {
        val DAILY_BUDGET = longPreferencesKey("daily_budget_bytes")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val MASTERS_WHILE_CHARGING_ONLY = booleanPreferencesKey("masters_while_charging_only")
        val DOWNLOADS_PAUSED = booleanPreferencesKey("downloads_paused")
        val PREVIEWS_PAUSED = booleanPreferencesKey("previews_paused")
        val APP_LOCK = booleanPreferencesKey("app_lock")
    }
}
