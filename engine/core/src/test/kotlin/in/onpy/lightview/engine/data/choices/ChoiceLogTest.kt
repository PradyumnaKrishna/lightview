// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.data.choices

import app.cash.sqldelight.db.QueryResult
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.data.identity.Fingerprint
import `in`.onpy.lightview.engine.testUser
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ChoiceLogTest {
    private val user = testUser()
    private val catalog = TestCatalog()
    private val clock = MutableClock()
    private val choices = testChoices(user, catalog.db, clock).also { it.syncMirror() }
    private val a = Fingerprint("a".repeat(64))
    private val b = Fingerprint("b".repeat(64))

    private fun favorites() =
        user
            .markSnapshot()
            .filter { it.mark == Mark.Favorite }
            .map { it.fingerprint }

    private fun ops() = user.userQueries.opCount().executeAsOne()

    private fun otherLog(fingerprint: Fingerprint, at: Long) =
        listOf(LoggedOp("other:$at", at, 0, "other", fingerprint.hex, Mark.Favorite.dbValue, "", "1"))

    @Test
    fun `an older merged log never brings back a choice changed since`() {
        choices.marks.mark(setOf(a), Mark.Favorite, on = true)
        clock.advance(Duration.ofMinutes(1))
        choices.marks.mark(setOf(a), Mark.Favorite, on = false)

        choices.mergeLog(otherLog(a, at = clock.millis() - 30_000))

        assertEquals(emptyList(), favorites())
    }

    @Test
    fun `a change made after merging a log dated ahead still wins`() {
        choices.mergeLog(otherLog(a, at = clock.millis() + Duration.ofHours(12).toMillis()))

        choices.marks.mark(setOf(a), Mark.Favorite, on = false)

        assertEquals(emptyList(), favorites())
    }

    @Test
    fun `a merged operation keeps its own time, so every phone ranks it alike`() {
        val ahead = clock.millis() + Duration.ofHours(12).toMillis()

        choices.mergeLog(otherLog(a, at = ahead))

        val ops = choices.log.ops()
        assertEquals(ahead, ops.single().at)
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
    fun `a held operation whose write fails stays held`() {
        val failing = Choices(user, catalog.db, clock, folderRows = { error("copy failed") })
        val at = clock.millis() + Duration.ofDays(2).toMillis()
        failing.mergeLog(listOf(LoggedOp("folder-op", at, 0, "other", "drive:root", FolderChoices.FOLDER, "", "drive")))

        clock.advance(Duration.ofDays(2))

        assertFailsWith<IllegalStateException> { failing.releaseHeld() }
        val held = user.userQueries.heldUntil(Long.MAX_VALUE).executeAsList()
        assertEquals(1, held.size)
    }

    @Test
    fun `merging a log brings its marks to the catalog, keeping the rest`() {
        choices.marks.mark(setOf(b), Mark.Hidden, on = true)

        val report = choices.mergeLog(otherLog(a, clock.millis()))

        assertEquals(1, report.marksAdded)
        assertEquals(
            setOf("${a.hex}:favorite", "${b.hex}:hidden"),
            catalogRows("SELECT fingerprint || ':' || kind FROM user_mark"),
        )
    }

    private fun catalogRows(sql: String): Set<String> =
        catalog.driver
            .executeQuery(null, sql, { cursor ->
                QueryResult.Value(buildSet { while (cursor.next().value) add(cursor.getString(0)!!) })
            }, 0)
            .value

    @Test
    fun `carrying choices to an edited file twice adds nothing the second time`() {
        choices.marks.mark(setOf(a), Mark.Favorite, on = true)

        choices.marks.carryOver(a, b)
        val once = ops()
        choices.marks.carryOver(a, b)

        assertEquals(once, ops())
        assertTrue(b in favorites())
    }

    private fun op(id: String, subject: String, field: String, value: String?, item: String = "") =
        LoggedOp(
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

        assertTrue(choices.log.ops().any { it.field == "rotation" })
        assertEquals(emptyList(), user.markSnapshot())
    }

    @Test
    fun `clearing choices of a file gone from this phone never leaves in an export`() {
        choices.marks.mark(setOf(a), Mark.Favorite, on = true)

        choices.marks.releaseUnreferenced(listOf(a))

        assertEquals(emptyList(), favorites())
        assertTrue(choices.log.ops().none { it.value == "0" }, "another phone that still has the file keeps its choice")
    }
}
