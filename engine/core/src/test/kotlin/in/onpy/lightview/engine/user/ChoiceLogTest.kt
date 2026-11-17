// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

import app.cash.sqldelight.db.QueryResult
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.testUser
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChoiceLogTest {
    private val user = testUser()
    private val catalog = TestCatalog()
    private val clock = MutableClock()
    private val choices = UserData(user, catalog.db, clock).also { it.syncMirror() }
    private val a = Fingerprint("a".repeat(64))
    private val b = Fingerprint("b".repeat(64))

    private fun favorites() =
        choices
            .snapshot()
            .marks
            .filter { it.mark == Mark.Favorite }
            .map { it.fingerprint }

    private fun ops() = user.userQueries.opCount().executeAsOne()

    private fun otherLog(fingerprint: Fingerprint, at: Long) =
        listOf(UserData.LoggedOp("other:$at", at, 0, "other", fingerprint.hex, Mark.Favorite.dbValue, "", "1"))

    @Test
    fun `an older merged log never brings back a choice changed since`() {
        choices.mark(setOf(a), Mark.Favorite, on = true)
        clock.advance(Duration.ofMinutes(1))
        choices.mark(setOf(a), Mark.Favorite, on = false)

        choices.mergeLog(otherLog(a, at = clock.millis() - 30_000))

        assertEquals(emptyList(), favorites())
    }

    @Test
    fun `a change made after merging a log dated ahead still wins`() {
        choices.mergeLog(otherLog(a, at = clock.millis() + Duration.ofHours(12).toMillis()))

        choices.mark(setOf(a), Mark.Favorite, on = false)

        assertEquals(emptyList(), favorites())
    }

    @Test
    fun `a merged operation keeps its own time, so every phone ranks it alike`() {
        val ahead = clock.millis() + Duration.ofHours(12).toMillis()

        choices.mergeLog(otherLog(a, at = ahead))

        assertEquals(ahead, choices.log().single().at)
    }

    @Test
    fun `an operation dated a year ahead waits until its time is near`() {
        choices.mergeLog(otherLog(a, at = clock.millis() + Duration.ofDays(365).toMillis()))
        val before = favorites()

        clock.advance(Duration.ofDays(365))
        choices.releaseHeld()

        assertEquals(emptyList(), before)
        assertEquals(listOf(a), favorites())
    }

    @Test
    fun `merging a log brings its marks and album items to the catalog, keeping the rest`() {
        choices.mark(setOf(b), Mark.Hidden, on = true)
        val album = choices.createAlbum(AlbumName.parse("Goa")!!)
        val at = clock.millis()

        val report =
            choices.mergeLog(
                otherLog(a, at) +
                    UserData.LoggedOp("other:item", at, 1, "other", album, "item", a.hex, "1"),
            )

        assertEquals(1, report.marksAdded)
        assertEquals(1, report.albumItemsAdded)
        assertEquals(
            setOf("${a.hex}:favorite", "${b.hex}:hidden", "$album:${a.hex}"),
            catalogRows("SELECT fingerprint || ':' || kind FROM user_mark") +
                catalogRows("SELECT album_id || ':' || fingerprint FROM user_album_item"),
        )
    }

    private fun catalogRows(sql: String): Set<String> =
        catalog.driver
            .executeQuery(null, sql, { cursor ->
                QueryResult.Value(buildSet { while (cursor.next().value) add(cursor.getString(0)!!) })
            }, 0)
            .value

    @Test
    fun `a deleted album's items stay in the log, and the choices equal a full refold`() {
        val album = choices.createAlbum(AlbumName.parse("Goa")!!)
        choices.addToAlbum(album, setOf(a, b))
        choices.mark(setOf(b), Mark.Hidden, on = true)
        choices.deleteAlbum(album)
        val opsBefore = ops()
        val folded = choices.snapshot()

        choices.refold()

        assertEquals(folded, choices.snapshot())
        assertEquals(emptyList(), folded.albums)
        assertEquals(opsBefore, ops(), "nothing in the log is ever deleted")
    }

    @Test
    fun `carrying choices to an edited file twice adds nothing the second time`() {
        choices.mark(setOf(a), Mark.Favorite, on = true)

        choices.carryOver(a, b)
        val once = ops()
        choices.carryOver(a, b)

        assertEquals(once, ops())
        assertTrue(b in favorites())
    }

    private fun op(id: String, subject: String, field: String, value: String?, item: String = "") =
        UserData.LoggedOp(
            id,
            at = 1,
            n = 0,
            origin = "other",
            subject = subject,
            field = field,
            item = item,
            value = value,
        )

    @Test
    fun `a malformed operation in an import is left out, and the choices stay readable`() {
        val report =
            choices.mergeLog(
                listOf(
                    op("bad-subject", "not-a-fingerprint", "favorite", "1"),
                    op("bad-value", a.hex, "hidden", "yes"),
                    op("good", b.hex, "favorite", "1"),
                ),
            )

        assertEquals(2, report.skipped)
        assertEquals(listOf(b), favorites())
    }

    @Test
    fun `an operation on a field this version doesn't know is kept for a newer one`() {
        choices.mergeLog(listOf(op("future", a.hex, "rotation", "90")))

        assertTrue(choices.log().any { it.field == "rotation" })
        assertEquals(emptyList(), choices.snapshot().marks)
    }

    @Test
    fun `clearing choices of a file gone from this phone never leaves in an export`() {
        choices.mark(setOf(a), Mark.Favorite, on = true)

        choices.releaseUnreferenced(listOf(a))

        assertEquals(emptyList(), favorites())
        assertTrue(choices.log().none { it.value == "0" }, "another phone that still has the file keeps its choice")
    }

    @Test
    fun `reverting to a copy's choices brings them back with new operations`() {
        choices.mark(setOf(a), Mark.Favorite, on = true)
        val copy = choices.snapshotOps()
        clock.advance(Duration.ofMinutes(1))
        choices.mark(setOf(a), Mark.Favorite, on = false)
        choices.mark(setOf(b), Mark.Favorite, on = true)
        val before = ops()

        clock.advance(Duration.ofMinutes(1))
        choices.revertTo(copy, choices.clockNow())

        assertEquals(listOf(a), favorites())
        assertTrue(ops() > before)
    }

    @Test
    fun `a revert done later never undoes a change made after it was asked`() {
        val copy = choices.snapshotOps()
        val asked = choices.clockNow()
        clock.advance(Duration.ofMinutes(1))
        choices.mark(setOf(a), Mark.Favorite, on = true)

        choices.revertTo(copy, asked)

        assertEquals(listOf(a), favorites())
    }
}
