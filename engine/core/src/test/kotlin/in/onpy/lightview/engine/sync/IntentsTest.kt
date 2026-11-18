// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.ClockTime
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IntentsTest {
    private class Memory : IntentSecrets {
        val kept = mutableMapOf<String, String>()

        override fun load(name: String) = kept[name]

        override fun save(name: String, text: String) {
            kept[name] = text
        }

        override fun delete(name: String) {
            kept -= name
        }

        override fun names() = kept.keys.toSet()
    }

    private val clock = MutableClock()
    private val secrets = Memory()
    private val intents = Intents(testUser(), secrets, clock)

    private fun newKey() = Passphrase.random().let { NewPassphrase(BackupKey.derive(it, logN = 4), it) }

    @Test
    fun `an intent that failed for a reason that passes is tried again after a backoff`() {
        val id = intents.restore("copy-1")

        intents.failed(id, SyncProblem.Unreachable(SourceError.Offline))

        assertTrue(intents.copyIntents().isEmpty())
        clock.now = intents.nextTry(setOf(IntentKind.Restore))!!
        assertEquals(listOf(id), intents.copyIntents().map { it.id })
    }

    @Test
    fun `an intent that failed for good is not tried again and stays until cancelled`() {
        val id = intents.revert("copy-1", ClockTime(clock.millis(), 0))

        intents.failed(id, SyncProblem.Damaged(1))
        clock.advance(Duration.ofDays(1))

        assertTrue(intents.copyIntents().isEmpty())
        assertTrue(intents.states().single().failed)
        intents.cancel(id)
        assertTrue(intents.states().isEmpty())
    }

    @Test
    fun `a secret that can't be read fails only its own intent`() {
        intents.remove("tab", newKey(), ClockTime(1, 0))
        val kept = newKey()
        intents.remove("phone", kept, ClockTime(2, 0))

        secrets.kept[secrets.kept.keys.first()] = "not a secret"

        val pending = intents.pending().single() as KeyIntent.Remove
        assertEquals("phone" to kept.passphrase, pending.stream to pending.newRecoveryKey?.passphrase)
        assertTrue(intents.states().single { it.target == "tab" }.failed)
    }
}
