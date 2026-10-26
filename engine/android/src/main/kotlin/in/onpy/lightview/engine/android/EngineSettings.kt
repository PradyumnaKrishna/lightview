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
 * User choices that govern background indexing.
 *
 * Kept outside the catalog, which is rebuildable and must never hold the only copy
 * of something the user chose.
 *
 * @property dailyBudgetBytes limit on bytes read from originals per local day.
 * @property wifiOnly run the daily index only on unmetered networks.
 */
data class EngineSettings(val dailyBudgetBytes: Long = 10_000_000_000, val wifiOnly: Boolean = true) {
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
        }
        return updated
    }

    private fun fromPreferences(prefs: Preferences): EngineSettings {
        val defaults = EngineSettings()
        return EngineSettings(
            dailyBudgetBytes = prefs[DAILY_BUDGET] ?: defaults.dailyBudgetBytes,
            wifiOnly = prefs[WIFI_ONLY] ?: defaults.wifiOnly,
        )
    }

    private companion object {
        val DAILY_BUDGET = longPreferencesKey("daily_budget_bytes")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
    }
}
