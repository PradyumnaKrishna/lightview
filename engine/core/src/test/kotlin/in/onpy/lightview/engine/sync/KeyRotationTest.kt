// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class KeyRotationTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val passphrase = Passphrase.parse("123456789012345678901234567890")!!
    private val startKey = BackupKey.derive(passphrase)
    private val a = Fingerprint("a".repeat(64))
    private val b = Fingerprint("b".repeat(64))

    /** One install of the library, joined with the passphrase, syncing as the pipeline's Choices stage does. */
    private inner class Device(name: String) {
        val db = testUser()
        val choices = UserData(db, TestCatalog().db, clock).also { it.syncMirror() }
        val store = SyncStore(db)
        val info = DeviceInfo(name, name, "test")
        var kept: BackupKey
        var membership: Membership

        init {
            val joined =
                assertIs<Joined.Ready>(joinLibrary(drive, kept = null, passphrase = passphrase, startWith = startKey))
            kept = joined.passphraseKey
            membership = Membership(joined.key, joined.keyring.id, joined.passphraseKey.salt)
        }

        val members = Members(drive, choices, store, info, clock) { membership = it }

        /** The keyring checked, then choices in and out, unless the key changed; the check's outcome. */
        fun sync(): Pair<Members.Checked, ChoiceSync.Report?> {
            val checked = members.check(membership, kept) { null }
            checked.newPassphrase?.let { kept = it.key }
            if (checked.problem == KeyProblem.KeyChanged) return checked to null
            return checked to ChoiceSync(drive, membership.key, choices, store, info, clock, membership.signer).run()
        }

        fun favorites() = choices.marked(setOf(a, b), Mark.Favorite)

        fun stream() = choices.syncState().stream
    }

    /** The newest batch [writer] published. */
    private fun newestBatch(writer: Device): AppDataFile {
        val names =
            (0 until writer.choices.syncState().next_seq).map {
                writer.membership.key.nameOf(Logical.ops(writer.stream(), it).name)
            }
        return drive.list().last { it.name == names.last() }
    }

    @Test
    fun `a device removed can't open what is written after the key rotates`() {
        val phone = Device("phone")
        val laptop = Device("laptop")
        repeat(2) { listOf(phone, laptop).forEach { it.sync() } }

        val newPassphrase = Passphrase.random()
        val recoveryKey = NewPassphrase(BackupKey.derive(newPassphrase), newPassphrase)
        val removed = phone.members.remove(phone.membership, laptop.stream(), recoveryKey)
        phone.kept = removed.newPassphrase!!.key
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync()

        val written = newestBatch(phone)
        assertEquals(
            DataKey.Opened.OtherKey,
            laptop.membership.key.open(written.name, drive.read(written.id, Long.MAX_VALUE)!!),
        )
        assertEquals(KeyProblem.KeyChanged, laptop.sync().first.problem)
    }

    @Test
    fun `a passphrase changed on one device rotates the key, and the other device still reads`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        repeat(2) { listOf(phone, tablet).forEach { it.sync() } }

        phone.kept = BackupKey.derive(Passphrase.random())
        phone.sync()
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync()
        tablet.sync()

        assertEquals(2, phone.membership.key.gen)
        assertEquals(setOf(a), tablet.favorites())
    }

    @Test
    fun `a file signed by a device that is no member, or altered after signing, is refused`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        repeat(2) { listOf(phone, tablet).forEach { it.sync() } }
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync()
        val altered = newestBatch(phone)
        clock.advance(Duration.ofMinutes(1))
        phone.choices.mark(setOf(b), Mark.Favorite, on = true)
        phone.sync()
        val forged = newestBatch(phone)
        val key = phone.membership.key

        // Sealed again: other bytes under the writer's signature.
        val plain = (key.open(altered.name, drive.read(altered.id, Long.MAX_VALUE)!!) as DataKey.Opened.Open)
        drive.update(altered.id, key.seal(plain.logical, plain.plain))
        // Signed again by a key holder whose card isn't in the roster.
        val bytes = drive.read(forged.id, Long.MAX_VALUE)!!
        drive.update(forged.id, bytes, DeviceKeys.random().signFile(forged.name, bytes))

        val report = tablet.sync().second!!

        assertEquals(2, report.damaged)
        assertEquals(emptySet(), tablet.favorites())
    }

    @Test
    fun `a file sealed under an older generation still opens for a member after the key rotates`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        repeat(2) { listOf(phone, tablet).forEach { it.sync() } }
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync()

        phone.kept = BackupKey.derive(Passphrase.random())
        phone.sync()
        tablet.sync()

        assertEquals(setOf(a), tablet.favorites())
    }

    @Test
    fun `the keyring stays at version 1 while a device of an older build is in use`() {
        drive.create(Keyring.FILE, Keyring.wrap(DataKey.random(), startKey, version = 1).encode().toByteArray())
        val phone = Device("phone")
        val tablet = Device("tablet")
        val version = {
            (
                readKeyring(
                    drive,
                    drive.list(Keyring.FILE).single(),
                ) as Keyring.Decoded.Valid
            ).keyring.version
        }
        // An older build's entry: it reads keyring version 1 only.
        ChoiceSync(drive, tablet.membership.key, tablet.choices, tablet.store, tablet.info, clock).run()
        val older = { entry: DeviceEntry -> entry.copy(keyring = 1) }
        DeviceEntries(
            drive,
            tablet.membership.key,
            tablet.choices,
            tablet.store,
            tablet.info,
            clock,
        ).write(force = true, older)

        repeat(2) { phone.sync() }
        assertEquals(1, version())

        DeviceEntries(
            drive,
            tablet.membership.key,
            tablet.choices,
            tablet.store,
            tablet.info,
            clock,
        ).write(force = true)
        repeat(2) { phone.sync() }
        assertEquals(2, version())
    }
}
