// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.library.previews.PreviewScope
import `in`.onpy.lightview.engine.smart.SmartPreferences
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.source.budget.DailyLimit
import `in`.onpy.lightview.engine.system.health.CheckKind
import `in`.onpy.lightview.engine.system.settings.EngineSettings
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class SettingsStoreTest {
    @Test
    fun everySettingReadsBackUnderTodaysKeys(): Unit =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val file = File(context.cacheDir, "settings-${System.nanoTime()}.preferences_pb")
            // Two DataStores on one file in a process throw, so both stores share this one.
            val data =
                PreferenceDataStoreFactory.create(
                    scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                    produceFile = { file },
                )
            val changed =
                EngineSettings(
                    work =
                        WorkPreferences(
                            onMobile = setOf(MobileData.Previews, MobileData.Backups),
                            mastersWhileChargingOnly = true,
                            backupsWhileChargingOnly = true,
                            analysisWhileChargingOnly = false,
                            downloadsPaused = true,
                            pausedUntil = Instant.ofEpochMilli(1_700_000_000_000),
                        ),
                    dailyLimit = DailyLimit.FiveGb,
                    previewScope = PreviewScope.LastYear,
                    originalCacheBytes = 42,
                    groupByDate = false,
                    timelineColumns = 5,
                    ignoredHealth = setOf(CheckKind.PowerSave, CheckKind.Storage),
                    syncBackup = BackupLevel.Complete,
                    smart = SmartPreferences(setOf("insightface"), PeopleMode.MostAccurate),
                )

            SettingsStore(data).update { changed }

            assertEquals(changed, SettingsStore(data).load())
            val stored = data.data.first().asMap()
            assertEquals(
                setOf(
                    "daily_limit",
                    "on_mobile",
                    "masters_while_charging_only",
                    "backups_while_charging_only",
                    "preview_scope",
                    "downloads_paused",
                    "paused_until",
                    "original_cache_bytes",
                    "group_by_date",
                    "timeline_columns",
                    "ignored_health",
                    "sync_backup",
                    "analysis_while_charging_only",
                    "licences_accepted",
                    "people_mode",
                ),
                stored.keys.mapTo(mutableSetOf()) { it.name },
            )
            file.delete()
        }
}
