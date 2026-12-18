// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.file

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.data.choices.Choices

internal fun PipelineHarness.backupWriter(choices: Choices = catalog.choices(user)) =
    BackupWriter(catalog.db, kept, choices, files, clock)

internal fun PipelineHarness.backupMerger(choices: Choices = catalog.choices(user)) =
    BackupMerger(catalog.db, kept, choices, files, clock)

internal fun syncItems(library: PipelineHarness, choices: Choices) =
    SyncItems(library.backupWriter(choices), library.backupMerger(choices), library.kept.contents, library.catalog.db)
