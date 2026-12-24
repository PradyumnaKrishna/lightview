// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.settings
import `in`.onpy.lightview.engine.backup.file.BackupLevel
import `in`.onpy.lightview.engine.library.previews.PreviewScope
import `in`.onpy.lightview.engine.system.health.CheckKind
import `in`.onpy.lightview.engine.work.WorkPreferences
import `in`.onpy.lightview.engine.work.budget.DailyLimit

/**
 * Kept outside the catalog, which is rebuildable and must never hold the only copy
 * of something the user chose.
 *
 * @property dailyLimit per local day, for background work only; opening an item is never limited.
 * @property originalCacheBytes 0 keeps only the original being viewed.
 * @property timelineColumns null for the default at the screen's width.
 * @property folderColumns as [timelineColumns], for a folder's tiles.
 */
data class EngineSettings(
    val work: WorkPreferences = WorkPreferences(),
    val dailyLimit: DailyLimit = DailyLimit.NotSet,
    val previewScope: PreviewScope = PreviewScope.All,
    val syncBackup: BackupLevel = BackupLevel.Data,
    val ignoredHealth: Set<CheckKind> = emptySet(),
    val originalCacheBytes: Long = 1_000_000_000,
    val groupByDate: Boolean = true,
    val timelineColumns: Int? = null,
    val folderColumns: Int? = null,
) {
    init {
        require(timelineColumns == null || timelineColumns > 0) { "Columns must be positive" }
        require(folderColumns == null || folderColumns > 0) { "Columns must be positive" }
        require(originalCacheBytes >= 0) { "The original cache cannot be negative" }
    }
}
