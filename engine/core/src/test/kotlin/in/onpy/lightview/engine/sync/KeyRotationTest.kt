// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.Fingerprint
import `in`.onpy.lightview.engine.user.Mark
import `in`.onpy.lightview.engine.user.UserData
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class KeyRotationTest {
    private val drive = FakeAppData()
    private val clock = MutableClock()
    private val passphrase = Passphrase.parse("123456789012345678901234567890")!!
    private val startKey = BackupKey.derive(passphrase)
    private val a = Fingerprint("a".repeat(64))
    private val b = Fingerprint("b".repeat(64))
    private val c = Fingerprint("c".repeat(64))

    /**
     * One install of the library, joined with [joinWith], syncing as the pipeline's Choices
     * stage does, through [data] (the shared Drive, or one that steps in on a request).
     */
    private inner class Device(name: String, joinWith: Passphrase = passphrase, val data: AppData = drive) {
        val db = testUser()
        val choices = UserData(db, TestCatalog().db, clock).also { it.syncMirror() }
        val store = SyncStore(db)
        val info = DeviceInfo(name, name, "test")
        var kept: BackupKey
        var membership: Membership

        init {
            val joined =
                assertIs<Joined.Ready>(joinLibrary(drive, kept = null, passphrase = joinWith, startWith = startKey))
            kept = joined.passphraseKey
            membership = Membership(joined.key, joined.keyring.id, joined.passphraseKey.salt)
        }

        val members = Members(data, choices, store, info, clock) { membership = it }

        /** The keyring checked, then choices in and out, unless the key changed; the check's outcome. */
        fun sync(): Pair<Members.Checked, ChoiceSync.Report?> {
            val checked = members.check(membership, kept) { null }
            adopt(checked)
            if (checked.problem == KeyProblem.KeyChanged) return checked to null
            return checked to ChoiceSync(data, membership.key, choices, store, info, clock, membership.signer).run()
        }

        /** Keeps the recovery key that came with [checked]'s generation as this device's, as the engine does. */
        fun adopt(checked: Members.Checked) {
            checked.newPassphrase?.let { kept = it.key }
            membership = members.adopted(checked.membership)
        }

        fun favorites() = choices.marked(setOf(a, b, c), Mark.Favorite)

        fun stream() = choices.syncState().stream
    }

    /**
     * The shared Drive, through which one device's requests go: [afterCreate] runs once,
     * after the next file is created; an update of file [answerLost] reaches Drive, but its
     * answer doesn't.
     */
    private inner class SteppedIn : AppData by drive {
        var afterCreate: (() -> Unit)? = null
        var answerLost: String? = null

        override fun create(name: String, bytes: ByteArray, properties: Map<String, String>): String =
            drive.create(name, bytes, properties).also {
                afterCreate?.let { step ->
                    afterCreate = null
                    step()
                }
            }

        override fun update(id: String, bytes: ByteArray, properties: Map<String, String>) {
            drive.update(id, bytes, properties)
            if (id == answerLost) {
                answerLost = null
                throw SourceException(SourceError.Offline, "The answer was lost")
            }
        }
    }

    private fun keyringId() = drive.list(Keyring.FILE).single().id

    private fun recoveryKey(passphrase: Passphrase) = NewPassphrase(BackupKey.derive(passphrase), passphrase)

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

    @Test
    fun `two rotations at once leave every member, and a device joining after, reading every other`() {
        val steppedIn = SteppedIn()
        val phone = Device("phone", data = steppedIn)
        val tablet = Device("tablet")
        val laptop = Device("laptop")
        repeat(2) { listOf(phone, tablet, laptop).forEach { it.sync() } }

        // The tablet's passphrase changes too, and it rotates while the phone writes its cards.
        steppedIn.afterCreate = {
            tablet.kept = BackupKey.derive(Passphrase.random())
            tablet.sync()
        }
        val newPassphrase = Passphrase.random()
        phone.kept = BackupKey.derive(newPassphrase)
        phone.sync()
        repeat(2) { listOf(phone, tablet, laptop).forEach { it.sync() } }
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        tablet.choices.mark(setOf(b), Mark.Favorite, on = true)
        laptop.choices.mark(setOf(c), Mark.Favorite, on = true)
        repeat(2) { listOf(phone, tablet, laptop).forEach { it.sync() } }
        val joiner = Device("joiner", joinWith = newPassphrase)
        repeat(2) { joiner.sync() }

        listOf(phone, tablet, laptop, joiner).forEach { assertEquals(setOf(a, b, c), it.favorites()) }
    }

    @Test
    fun `removing a device again after the first answer was lost keeps the first rotation`() {
        val steppedIn = SteppedIn()
        val phone = Device("phone", data = steppedIn)
        val tablet = Device("tablet")
        val laptop = Device("laptop")
        repeat(2) { listOf(phone, tablet, laptop).forEach { it.sync() } }

        steppedIn.answerLost = keyringId()
        assertFailsWith<SourceException> {
            phone.members.remove(phone.membership, laptop.stream(), recoveryKey(Passphrase.random()))
        }
        val again = phone.members.remove(phone.membership, laptop.stream(), recoveryKey(Passphrase.random()))
        phone.adopt(again)
        phone.choices.mark(setOf(a), Mark.Favorite, on = true)
        phone.sync()
        repeat(2) { tablet.sync() }

        assertEquals(null, again.problem)
        assertEquals(setOf(a), tablet.favorites())
        assertEquals(KeyProblem.KeyChanged, laptop.sync().first.problem)
    }

    @Test
    fun `a new key taken but its recovery key not yet kept never rotates back to the old one`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        repeat(2) { listOf(phone, tablet).forEach { it.sync() } }
        val newPassphrase = Passphrase.random()
        phone.kept = BackupKey.derive(newPassphrase)
        phone.sync()

        // Taken, then the process ends before the tablet keeps the recovery key that came with it.
        tablet.members.check(tablet.membership, tablet.kept) { null }
        tablet.sync()

        assertIs<Joined.WrongPassphrase>(joinLibrary(drive, kept = null, passphrase = passphrase, startWith = null))
        assertIs<Joined.Ready>(joinLibrary(drive, kept = null, passphrase = newPassphrase, startWith = null))
    }

    @Test
    fun `a planted file that inflates past what its kind holds is refused, not inflated`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        repeat(2) { listOf(phone, tablet).forEach { it.sync() } }
        val key = phone.membership.key
        val logical = Logical.ops(phone.stream(), 99).name
        // Gzip members back to back: 4 MiB of them inflate to 4 GiB.
        val zeros = gzip(ByteArray(64 shl 20))
        val packed =
            ByteArrayOutputStream()
                .apply {
                    write(gzip(JSONObject().put("name", logical).toString().toByteArray() + 0.toByte()))
                    repeat(64) { write(zeros) }
                }.toByteArray()
        val name = key.nameOf(logical)
        val sealed = key.sealPacked(packed)
        drive.create(
            name,
            sealed,
            key.propertiesOf(FileKind.Ops, name) + phone.membership.signer!!.signFile(name, sealed),
        )

        assertEquals(1, tablet.sync().second!!.damaged)
    }

    @Test
    fun `a member offline across a removal refuses the removed device's own rotation`() {
        val phone = Device("phone")
        val tablet = Device("tablet")
        val laptop = Device("laptop")
        repeat(2) { listOf(phone, tablet, laptop).forEach { it.sync() } }
        phone.adopt(phone.members.remove(phone.membership, laptop.stream(), recoveryKey(Passphrase.random())))

        // The laptop, removed, still holds generation 1 and its own keys: it makes a generation
        // of its own, its card, and a keyring with a box for the tablet, signed by itself.
        val forged = laptop.membership.key.rotated()
        val signer = laptop.membership.signer!!
        val ownPassphrase = Passphrase.random()
        val ownKey = BackupKey.derive(ownPassphrase)
        val card = Card(laptop.stream(), forged.gen, signer.signKey, signer.boxKey, laptop.stream())
        drive.createSealed(forged, card.logical, card.encode(), signer)
        val tabletCard =
            laptop.store
                .roster(1)
                .members
                .single { it.stream == tablet.stream() }
        val box =
            MemberGift(
                laptop.stream(),
                tablet.stream(),
                forged,
                ownKey,
                ownPassphrase,
            ).box(tabletCard, signer, forged.id)
        drive.update(keyringId(), Keyring.wrap(forged, ownKey, listOf(box)).encode().toByteArray())

        assertEquals(KeyProblem.KeyChanged, tablet.sync().first.problem)
        assertEquals(1, tablet.membership.key.gen)
    }

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
}
