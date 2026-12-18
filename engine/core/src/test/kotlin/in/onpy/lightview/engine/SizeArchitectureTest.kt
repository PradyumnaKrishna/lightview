// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import com.lemonappdev.konsist.api.Konsist
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A class, object or interface declares at most ten functions: past that, it likely owns more than one
 * thing. The ones over the limit are listed in [KNOWN] with their counts, which may only go down: a new
 * one fails, and so does a count that changed or a class that is gone but still listed. Pigeon's
 * generated files are left out.
 */
class SizeArchitectureTest {
    @Test
    fun `classes declare at most ten functions`() {
        val scope =
            MODULES.map { Konsist.scopeFromProduction(it) }.reduce { all, module -> all + module } +
                Konsist.scopeFromDirectory(HOST)
        val types =
            scope.classes(includeNested = true, includeLocal = false) + scope.objects(includeNested = true) +
                scope.interfaces(includeNested = true)
        val over =
            types
                .filterNot { it.containingFile.name.endsWith(".g") }
                .associate {
                    it.fullyQualifiedName!!.replace("`", "").removePrefix("$ROOT.") to
                        it.functions(includeNested = false, includeLocal = false).size
                }.filterValues { it > LIMIT }
                .toSortedMap()

        assertEquals(KNOWN, over)
    }

    private companion object {
        const val ROOT = "in.onpy.lightview"
        const val LIMIT = 10
        val MODULES = listOf("engine/core", "engine/ml", "engine/android")
        const val HOST = "app/android/app/src/main/kotlin"
        val KNOWN =
            sortedMapOf(
                "engine.Engine" to 46,
                "engine.android.LightViewEngine" to 43,
                "engine.android.backup.Backups" to 13,
                "engine.android.media.Originals" to 16,
                "engine.android.media.OwnerReads" to 18,
                "engine.android.phone.PhoneMediaStore" to 19,
                "engine.android.work.Schedule" to 12,
                "engine.backup.file.LibraryBackup" to 23,
                "engine.backup.keys.BackupKeys" to 17,
                "engine.backup.sync.ChoiceSync" to 12,
                "engine.backup.sync.ContentSync" to 11,
                "engine.backup.sync.LibrarySync" to 40,
                "engine.backup.sync.crypto.DataKey" to 19,
                "engine.backup.sync.crypto.Epoch.Companion" to 11,
                "engine.backup.sync.epochs.Keys" to 35,
                "engine.backup.sync.space.AppData" to 13,
                "engine.backup.sync.space.DriveAppData" to 22,
                "engine.backup.sync.state.Intents" to 15,
                "engine.backup.sync.state.SyncStore" to 58,
                "engine.browse.search.SearchIndex" to 11,
                "engine.browse.timeline.Library" to 24,
                "engine.data.choices.PersonChoices" to 22,
                "engine.data.choices.UserData" to 51,
                "engine.data.kept.KeptStore" to 29,
                "engine.library.folders.Folders" to 29,
                "engine.library.previews.PreviewProcessor" to 24,
                "engine.library.scan.Scanner" to 23,
                "engine.library.tidy.Maintenance" to 15,
                "engine.media.tags.IsoBoxes.BoxReader" to 16,
                "engine.media.tags.Parser" to 17,
                "engine.models.ModelDownloads" to 16,
                "engine.models.ModelFetcher" to 14,
                "engine.models.Models" to 15,
                "engine.smart.SmartFeatures" to 18,
                "engine.smart.analysis.Analysis" to 26,
                "engine.smart.analysis.Device" to 15,
                "engine.smart.derived.DerivedStore" to 39,
                "engine.smart.people.FaceGroups.Sets" to 11,
                "engine.smart.people.People" to 29,
                "engine.smart.photosearch.PhotoSearch" to 12,
                "engine.source.budget.DownloadBudget" to 14,
                "engine.source.crypt.NameCipher" to 12,
                "engine.source.drive.DriveSource" to 14,
                "engine.system.health.Issues" to 12,
                "host.BackupHost" to 13,
                "host.HealthHost" to 20,
                "host.PeopleHost" to 24,
                "host.SearchHost" to 15,
                "host.SourcesHost" to 28,
                "host.SyncHost" to 13,
            )
    }
}
