// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.settings

import `in`.onpy.lightview.engine.backup.BackupLevel
import `in`.onpy.lightview.engine.budget.DailyLimit
import `in`.onpy.lightview.engine.library.CheckKind
import `in`.onpy.lightview.engine.ml.PeopleMode
import `in`.onpy.lightview.engine.pipeline.DataKind
import `in`.onpy.lightview.engine.sync.BackupEvery
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Kept outside the catalog, which is rebuildable and must never hold the only copy
 * of something the user chose.
 *
 * @property dailyLimit per local day, for background work only; opening an item is never limited.
 * @property pausedUntil null while not paused, or paused until the user resumes.
 * @property workInForeground a foreground service outlives a job's ten minutes and OEM battery
 *   managers; used only when the app is exempt from battery optimisation.
 * @property originalCacheBytes 0 keeps only the original being viewed.
 * @property timelineColumns null for the default at the screen's width.
 * @property licencesAccepted per device, never synced or backed up.
 * @property peopleMode per device, never synced or backed up.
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
    val licencesAccepted: Set<String> = emptySet(),
    val peopleMode: PeopleMode = PeopleMode.Standard,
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
