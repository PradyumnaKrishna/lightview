// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.viewer

import `in`.onpy.lightview.engine.browse.ExportRun
import `in`.onpy.lightview.engine.browse.FakeOriginals
import `in`.onpy.lightview.engine.browse.ItemExport
import `in`.onpy.lightview.engine.browse.ShareFolder
import `in`.onpy.lightview.engine.data.choices.Mark
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.work.OwnerReadGate
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ExportsTest {
    private val setup = ViewerSetup()
    private val exports = setup.exports

    @Test
    fun `hidden, gone and phone items are refused item by item, the rest saved`() =
        runBlocking {
            setup.listed("hidden.jpg", "a.jpg")
            val fingerprint =
                setup.harness.catalog.db.assetMetadataQueries
                    .fingerprintsOf(listOf(setup.idOf("hidden.jpg")))
                    .executeAsOne()
                    .fingerprint!!
            setup.harness.choices.marks
                .mark(setOf(Fingerprint(fingerprint)), Mark.Hidden, true)
            val (_, phone) = setup.harness.onPhone(setup.phone, "p.jpg")

            val run = exports.saveOriginals(listOf(setup.idOf("hidden.jpg"), "gone", phone, setup.idOf("a.jpg")))

            assertEquals(
                listOf(ItemExport.Hidden, ItemExport.Gone, ItemExport.OnPhone("phone:1", "p.jpg")),
                run.results.take(3),
            )
            assertIs<ItemExport.Done>(run.results[3])
            assertEquals(listOf(setup.idOf("a.jpg")), setup.originals.saved)
        }

    @Test
    fun `on a metered network with originals off mobile data, an export waits as a whole`() =
        runBlocking {
            setup.listed("a.jpg", "b.jpg")
            setup.metered(originalsOnMobile = false)

            val run = exports.shareOriginals(listOf(setup.idOf("a.jpg"), setup.idOf("b.jpg")))

            assertEquals(List(2) { ItemExport.WaitingForWifi }, run.results)
            assertEquals(emptyList(), setup.downloads.ended)
        }

    @Test
    fun `an export of videos only is named as videos, and a mix as photos`() =
        runBlocking {
            setup.listed("v.mp4", "w.mp4", "a.jpg")
            val (v, w, a) = listOf("v.mp4", "w.mp4", "a.jpg").map(setup::idOf)

            exports.saveOriginals(listOf(v, w))
            exports.shareOriginals(listOf(v, a))

            assertEquals(listOf(true, false), setup.downloads.videos)
        }

    @Test
    fun `a share the user stopped reports stopped and shares nothing`() =
        runBlocking {
            setup.listed("a.jpg")
            setup.downloads.stopping = true

            assertEquals(ExportRun(emptyList(), stopped = true), exports.shareOriginals(listOf(setup.idOf("a.jpg"))))
            assertEquals(emptyList(), setup.originals.shared)
        }

    @Test
    fun `sharing previews reads nothing from the source, and holds no gate`() =
        runBlocking {
            val gate = OwnerReadGate()
            val held = mutableListOf<Boolean>()
            val originals =
                object : FakeOriginals() {
                    override fun startShare(): ShareFolder.Share = super.startShare().also { held += gate.held() }
                }
            val setup = ViewerSetup(originals = originals, gate = gate)
            setup.harness.indexed("a.jpg")
            val opens = setup.source.opens

            assertIs<ItemExport.Done>(setup.exports.sharePreviews(listOf(setup.idOf("a.jpg"))).single())
            assertEquals(opens, setup.source.opens)
            assertEquals(listOf(false), held)
        }

    @Test
    fun `saving an original past the daily limit saves it and counts it`() =
        runBlocking {
            setup.listed("a.jpg")
            val held = mutableListOf<Boolean>()
            setup.source.onRead = { held += setup.gate.held() }
            val read = setup.source.bytesRead

            assertIs<ItemExport.Done>(exports.saveOriginals(listOf(setup.idOf("a.jpg"))).results.single())
            assertTrue(held.isNotEmpty() && held.all { it }, "$held")
            assertTrue(setup.source.bytesRead > read)
            assertEquals(setup.source.bytesRead - read, setup.budget.usedToday())
        }
}
