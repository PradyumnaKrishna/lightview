// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.state
import `in`.onpy.lightview.engine.testUser
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MilestoneTest {
    private val db = testUser()

    @Test
    fun `a milestone is reached once per library, after the store is opened again too`() {
        assertTrue(SyncStore(db).reached("library-1", Milestone.BackedUp))

        val again = SyncStore(db)

        assertFalse(again.reached("library-1", Milestone.BackedUp))
        assertTrue(again.reached("library-2", Milestone.BackedUp))
    }

    @Test
    fun `an awaited milestone is reached only once awaited`() {
        val store = SyncStore(db)

        assertFalse(store.reached("library-1", Milestone.CollectionsReady))
        store.await("library-1", listOf(Milestone.CollectionsReady))

        assertTrue(store.reached("library-1", Milestone.CollectionsReady))
        assertFalse(store.reached("library-1", Milestone.CollectionsReady))
    }

    @Test
    fun `a device that joined before anything was listed is told once what it fetched is complete`() {
        val store = SyncStore(db)
        store.await("library-1", listOf(Milestone.ContentsRestored))

        // Nothing listed yet, so nothing wanted: not complete, and not settled.
        assertFalse(store.fetchedContents("library-1", fetched = false) { false })

        assertTrue(store.fetchedContents("library-1", fetched = true) { true })
    }
}
