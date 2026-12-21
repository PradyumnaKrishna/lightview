// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.viewer

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.browse.BrowsePorts
import `in`.onpy.lightview.engine.browse.FakeDownloads
import `in`.onpy.lightview.engine.browse.FakeOriginals
import `in`.onpy.lightview.engine.browse.FakePlayers
import `in`.onpy.lightview.engine.browse.Players
import `in`.onpy.lightview.engine.browse.timeline.PeopleFaces
import `in`.onpy.lightview.engine.common.MemoryPreference
import `in`.onpy.lightview.engine.library.connections.FolderSources
import `in`.onpy.lightview.engine.library.folders.testFolders
import `in`.onpy.lightview.engine.media.tags.testJpeg
import `in`.onpy.lightview.engine.source.FakePhoneMedia
import `in`.onpy.lightview.engine.source.budget.DownloadBudget
import `in`.onpy.lightview.engine.work.MobileData
import `in`.onpy.lightview.engine.work.OwnerReadGate
import `in`.onpy.lightview.engine.work.PhoneState
import `in`.onpy.lightview.engine.work.Power
import `in`.onpy.lightview.engine.work.WorkPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/** A viewer and its exports over a [PipelineHarness], with the day's limit already spent. */
internal class ViewerSetup(
    val players: Players = FakePlayers(),
    val originals: FakeOriginals = FakeOriginals(),
    val gate: OwnerReadGate = OwnerReadGate(),
) {
    val harness = PipelineHarness()
    val source = harness.source
    val phone = FakePhoneMedia()
    val downloads = FakeDownloads()
    val budget = DownloadBudget(harness.catalog.db, dailyLimitBytes = 0)
    private val network =
        MutableStateFlow(PhoneState(online = true, metered = false, power = Power.Charging, saver = false))
    private val prefs = MemoryPreference(WorkPreferences())
    private val ports = BrowsePorts(phone, originals, players, downloads)
    private val local = FolderSources { kind, _ -> source.takeIf { kind == "local" } }
    private val sources = testFolders(harness.catalog.db, harness.choices.folders, phone = phone, extra = local).sources
    private val rules = OwnerReadRules(harness.catalog.db, sources, budget, prefs, network, gate)
    private val faces = PeopleFaces(harness.catalog.db, harness.people.moves)
    val viewer = Viewer(harness.catalog.db, harness.files, harness.masters(), rules, ports, faces, Dispatchers.IO)
    val exports = Exports(harness.catalog.db, harness.files, rules, ports, Dispatchers.IO)

    suspend fun metered(originalsOnMobile: Boolean) {
        network.value = network.value.copy(metered = true)
        val wanted = setOf(MobileData.Originals)
        prefs.update { it.copy(onMobile = if (originalsOnMobile) it.onMobile + wanted else it.onMobile - wanted) }
    }

    /** Listed and read, with no preview kept; each file's bytes differ from [PipelineHarness.indexed]'s. */
    suspend fun listed(vararg names: String) {
        for ((i, name) in names.withIndex()) source.put(name, testJpeg("2024:03:${10 + i} 10:00:00"))
        harness.list()
        harness.readDetails()
    }

    fun idOf(locator: String): String = harness.catalog.assetAt(locator)!!.id

    fun setMetadata(locator: String, set: String) =
        harness.catalog.driver.execute(null, "UPDATE asset_metadata SET $set WHERE asset_id = '${idOf(locator)}'", 0)
}

/** True while a user's read holds background work back. */
internal fun OwnerReadGate.held(): Boolean = runBlocking { withTimeoutOrNull(50.milliseconds) { awaitIdle() } } == null
