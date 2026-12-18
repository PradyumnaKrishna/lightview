// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine

import com.lemonappdev.konsist.api.Konsist
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [Engine] and the Android engine are facades: what the app may call on them is listed here, and the
 * lists may only shrink, so a new public member fails until it is listed, and so does one gone but still
 * listed. A new behaviour belongs on the component that owns it, reached through the facade's property.
 */
class FacadeArchitectureTest {
    @Test
    fun `the engine's public members are the listed ones`() {
        assertEquals(ENGINE, publicMembers("engine/core", "Engine"))
    }

    @Test
    fun `the Android engine's public members are the listed ones`() {
        assertEquals(ANDROID_ENGINE, publicMembers("engine/android", "LightViewEngine"))
    }

    private fun publicMembers(module: String, name: String): Set<String> {
        val facade = Konsist.scopeFromProduction(module).classes().single { it.name == name }
        val companion = facade.objects(includeNested = false).filter { it.hasCompanionModifier }
        val members =
            facade.functions(includeNested = false) + facade.properties(includeNested = false) +
                companion.flatMap { it.functions(includeNested = false) + it.properties(includeNested = false) }
        return members.filter { it.hasPublicOrDefaultModifier }.map { it.name }.toSortedSet()
    }

    private companion object {
        val ENGINE =
            sortedSetOf(
                "addDriveFolder",
                "addFolder",
                "addPhone",
                "backupKeys",
                "checkAccess",
                "clearOriginalCache",
                "close",
                "deleteGone",
                "downloadPreviewsNow",
                "driveSpace",
                "facesShown",
                "files",
                "folders",
                "health",
                "ignoreCheck",
                "indexNow",
                "issues",
                "lanes",
                "library",
                "libraryBackup",
                "libraryFolders",
                "libraryStatus",
                "maintenance",
                "mobileConsentNeeded",
                "opened",
                "ownerReads",
                "ownerSource",
                "phoneIndex",
                "phoneThumbnail",
                "prepareSearch",
                "previewEstimates",
                "previews",
                "readDetailsNow",
                "reconnectFolder",
                "removeFolder",
                "repair",
                "resolveHeldSweep",
                "search",
                "setMark",
                "settings",
                "showFolder",
                "signIn",
                "smartFeatures",
                "start",
                "status",
                "storage",
                "suggest",
                "sync",
                "syncNow",
                "syncStore",
                "trash",
                "trashed",
                "trimMemory",
                "uiHidden",
                "whileOpen",
                "work",
            )

        val ANDROID_ENGINE =
            sortedSetOf(
                "activity",
                "addDriveFolder",
                "addPhone",
                "backups",
                "clearOriginalCache",
                "create",
                "deleteGone",
                "diagnostics",
                "downloadPreviewsNow",
                "downloads",
                "drive",
                "driveSpace",
                "facesShown",
                "folders",
                "health",
                "ignoreCheck",
                "indexNow",
                "issues",
                "lanes",
                "library",
                "libraryFolders",
                "libraryStatus",
                "maintenance",
                "mobileConsentNeeded",
                "pauseDownloads",
                "phoneAccess",
                "phoneChanged",
                "phoneThumbnail",
                "prepareSearch",
                "previewEstimates",
                "readDetailsNow",
                "reads",
                "reconnectFolder",
                "reliability",
                "removeFolder",
                "repair",
                "resolveHeldSweep",
                "resumeDownloads",
                "search",
                "setMark",
                "settings",
                "settingsChanges",
                "showFolder",
                "signIn",
                "smartFeatures",
                "start",
                "status",
                "storage",
                "suggest",
                "sync",
                "syncNow",
                "trash",
                "trashed",
                "trimMemory",
                "uiHidden",
                "updateSettings",
            )
    }
}
