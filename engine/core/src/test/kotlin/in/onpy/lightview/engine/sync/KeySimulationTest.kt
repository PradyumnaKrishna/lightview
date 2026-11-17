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
import java.io.File
import java.security.MessageDigest
import java.time.Duration
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The library's keys over several devices, at random: each
 * turns sync on, removes another device, changes the recovery key, marks favorites, runs
 * the Keys and Choices stages in any order (Choices also while Keys is held back), goes
 * offline and back, and crashes between any two Drive writes, with a fixed seed per run.
 * Removals asked before the library has epochs, and key changes before and after removals
 * on one device, come up among them. Once every device has synced the rest, and the user
 * has given the recovery key to every device that lost it without being removed:
 *
 * - every member takes the same head;
 * - every member opens every file a member wrote;
 * - a removed device holds no key from its removal on, nor the recovery key that opens the head;
 * - every member's recovery key opens the head, and none a device replaced with a later one of its own;
 * - nothing a member wrote is deleted by another device, but epochs superseded.
 */
class KeySimulationTest {
    private class Crash : RuntimeException()

    private inner class World(seed: Int) {
        val random = Random(seed)
        val clock = MutableClock()
        val drive = FakeAppData()
        var crashes = true

        /** Whether another device's Keys stage runs inside this one's, between its listing and its write. */
        var nested = false

        val creator = mutableMapOf<String, Device>()
        val deletedOthers = mutableListOf<String>()

        val made = mutableListOf<Pair<Device, NewPassphrase>>()

        val targeted = mutableSetOf<String>()

        val devices = List(DEVICES) { Device("device-$it", this) }

        fun draw(): NewPassphrase =
            Passphrase.random().let { NewPassphrase(fakeDerive(it, ByteArray(16).also(random::nextBytes)), it) }
    }

    /** Drive as one device reaches it: offline when it is, and crashing around writes. */
    private class Faulty(private val world: World, private val device: Device) : AppData by world.drive {
        private val drive = world.drive

        private fun reach() {
            if (device.offline) throw SourceException(SourceError.Offline, "offline")
        }

        private fun <T> write(op: () -> T): T {
            reach()
            if (world.crashes && world.random.nextInt(CRASH) == 0) throw Crash()
            return op().also { if (world.crashes && world.random.nextInt(CRASH) == 0) throw Crash() }
        }

        override fun list(prefix: String) = reach().let { drive.list(prefix) }

        override fun isEmpty() = reach().let { drive.isEmpty() }

        override fun startToken() = reach().let { drive.startToken() }

        override fun changes(token: String) = reach().let { drive.changes(token) }

        override fun file(id: String) = reach().let { drive.file(id) }

        override fun read(id: String, most: Long) = reach().let { drive.read(id, most) }

        override fun create(name: String, bytes: ByteArray, properties: Map<String, String>): String {
            // Another device publishes between this one's listing and its epoch: a fork.
            if (world.crashes && !world.nested && Epoch.isEpoch(name) && world.random.nextInt(3) == 0) {
                world.nested = true
                try {
                    world.devices
                        .filter { it !== device }
                        .random(world.random)
                        .runKeys()
                } finally {
                    world.nested = false
                }
            }
            return write { drive.create(name, bytes, properties).also { world.creator[it] = device } }
        }

        override fun create(name: String, content: File, properties: Map<String, String>) =
            write { drive.create(name, content, properties).also { world.creator[it] = device } }

        override fun update(id: String, bytes: ByteArray, properties: Map<String, String>) =
            write { drive.update(id, bytes, properties) }

        override fun setProperties(id: String, properties: Map<String, String>) =
            write { drive.setProperties(id, properties) }

        override fun delete(id: String) =
            write {
                val others = world.creator[id]?.let { it !== device } == true
                if (others && drive.file(id)?.name?.startsWith(Epoch.PREFIX) == false) world.deletedOthers += id
                drive.delete(id)
            }
    }

    private class Asked : KeyIntents {
        val list = mutableListOf<KeyIntent>()
        private var next = 1L

        fun add(make: (Long) -> KeyIntent) {
            list += make(next++)
        }

        override fun pending() = list.toList()

        override fun satisfied(id: Long) {
            list.removeAll { it.id == id }
        }

        override fun failed(id: Long, problem: SyncProblem) = Unit
    }

    private inner class Device(val name: String, private val world: World) {
        val db = testUser()
        val user = UserData(db, TestCatalog().db, world.clock).also { it.syncMirror() }
        val store = SyncStore(db)
        val info = DeviceInfo(name, name, "test")
        val asked = Asked()
        val data = Faulty(world, this)
        var offline = false
        var membership: Membership? = null
        var recovery: NewPassphrase? = null
        var problem: SyncProblem? = null
        var needsKey = false

        val local =
            object : LocalKeys {
                override fun membership() = membership

                override fun keep(membership: Membership) {
                    this@Device.membership = membership
                }

                override fun passphraseKey() = recovery?.key

                override fun passphrase() = recovery?.passphrase

                override fun passphraseKnown() = recovery?.passphrase != null

                override fun adopt(recovery: NewPassphrase) {
                    val text =
                        recovery.passphrase ?: this@Device.recovery?.takeIf { it.key.sameAs(recovery.key) }?.passphrase
                    this@Device.recovery = NewPassphrase(recovery.key, text)
                }
            }

        val stream: String get() = user.syncState().stream

        private fun keys() = Keys(data, user, store, { info }, world.clock, local, asked, ::fakeDerive)

        val member: Membership? get() =
            membership?.takeIf {
                it.head != null && problem != SyncProblem.KeyChanged &&
                    !needsKey
            }

        fun runKeys() =
            survive {
                val report = keys().run(join = !needsKey)
                problem = report.problem
                report.turnOn?.let { needsKey = it is Unlock.State.NeedsKey }
            }

        fun runChoices() {
            val m = membership ?: return
            if (problem == SyncProblem.KeyChanged) return
            survive {
                ChoiceSync(
                    data,
                    m.key,
                    user,
                    store,
                    info,
                    world.clock,
                    m.signer,
                    keys().roster(m),
                    m.head,
                ).run()
            }
        }

        fun turnOn(passphrase: Passphrase?) {
            asked.list.removeAll { it is KeyIntent.TurnOn }
            asked.add { KeyIntent.TurnOn(it, passphrase) }
            needsKey = false
        }

        /** Remove device [target], as LibrarySync asks it: a new key drawn once the library has epochs, kept here once published. */
        fun remove(target: String) {
            if (asked.list.any { it is KeyIntent.Remove && it.stream == target } || target == stream) return
            val key = membership?.head?.let { world.draw() }
            key?.let { world.made += this to it }
            world.targeted += target
            asked.add { KeyIntent.Remove(it, target, key) }
        }

        fun changeKey() {
            val key = world.draw()
            recovery = key
            world.made += this to key
            asked.add { KeyIntent.ChangeKey(it, key) }
        }

        fun favorites() = user.marked(FINGERPRINTS.toSet(), Mark.Favorite)

        private fun survive(run: () -> Unit) {
            try {
                run()
            } catch (_: Crash) {
            } catch (_: SourceException) {
            }
        }
    }

    @Test
    fun `members agree on the head and read each other, removed devices read nothing new`() {
        repeat(SEEDS) { simulate(it) }
    }

    private fun simulate(seed: Int) {
        val world = World(seed)
        val (first) = world.devices
        // The user set a recovery key on the first device, which starts the library.
        first.recovery = world.draw().also { world.made += first to it }
        first.turnOn(null)
        repeat(STEPS) {
            world.clock.advance(Duration.ofSeconds(world.random.nextLong(1, 600)))
            act(world, world.devices.random(world.random))
        }
        settle(world, seed)
    }

    private fun act(world: World, device: Device) {
        val random = world.random
        when (random.nextInt(12)) {
            0, 1, 2 -> {
                device.runKeys()
            }

            3, 4 -> {
                device.runChoices()
            }

            5 -> {
                device.user.mark(setOf(FINGERPRINTS.random(random)), Mark.Favorite, on = random.nextBoolean())
            }

            6 -> {
                if (device.membership == null ||
                    device.problem == SyncProblem.KeyChanged
                ) {
                    device.turnOn(ownerKey(world))
                }
            }

            7 -> {
                world.devices.map { it.stream }.filter { it.isNotEmpty() }.randomOrNull(random)?.let {
                    if (device.membership !=
                        null
                    ) {
                        device.remove(it)
                    }
                }
            }

            8 -> {
                if (device.membership != null) device.changeKey()
            }

            9 -> {
                device.offline = !device.offline
            }

            10 -> {
                if (random.nextInt(20) == 0) world.clock.advance(Duration.ofDays(31))
            }

            else -> {
                device.runKeys().also { device.runChoices() }
            }
        }
    }

    private fun ownerKey(world: World): Passphrase? =
        world.devices.mapNotNull { d -> d.member?.let { d.recovery?.passphrase } }.randomOrNull(world.random)
            ?: world.devices.firstNotNullOfOrNull { it.recovery?.passphrase }

    private fun settle(world: World, seed: Int) {
        world.crashes = false
        world.devices.forEach { it.offline = false }
        val rounds = { repeat(ROUNDS) { world.devices.forEach { it.runKeys().also { _ -> it.runChoices() } } } }
        repeat(2) {
            rounds()
            val key = ownerKey(world)
            world.devices
                .filter { it.member == null && (it.membership == null || it.stream !in world.targeted) }
                .forEach { it.turnOn(key) }
        }
        rounds()
        check(world, seed)
    }

    private fun check(world: World, seed: Int) {
        val members = world.devices.filter { it.member != null }
        assertTrue(members.isNotEmpty(), "seed $seed: no device is a member")
        val heads = members.map { it.member!!.head }.toSet()
        assertEquals(1, heads.size, "seed $seed: members disagree on the head")
        val any = members.first()
        val epochs =
            any.store
                .epochs()
                .values
                .mapNotNull {
                    Epoch.parse(
                        Epoch.PREFIX + it.id,
                        it.bytes,
                    )
                }.associateBy { it.id }
        val cards = any.store.epochCards().groupBy({ it.epoch }, { it.member })
        val tree = EpochTree(epochs, cards, EpochTree.rootOf(epochs, heads.single()!!))
        val head = tree.head
        assertEquals(head.id, heads.single(), "seed $seed: the head isn't the tree's")
        val roster = tree.roster(head).keys
        members.forEach { assertTrue(it.stream in roster, "seed $seed: ${it.name} is no member at the head") }

        val writers = members.toSet()
        for (file in world.drive.list()) {
            if (world.creator[file.id] !in writers || any.member!!.key.kindOf(file) == null) continue
            val bytes = world.drive.read(file.id, Long.MAX_VALUE)!!
            for (m in members) {
                assertTrue(
                    m.member!!.key.open(file.name, bytes) is DataKey.Opened.Open,
                    "seed $seed: ${m.name} can't open a file ${world.creator[file.id]?.name} wrote",
                )
            }
        }

        for (removed in world.devices.filter { it.membership?.head != null && it.stream !in roster }) {
            val held = removed.membership!!.key
            val since = tree.chain.takeWhile { removed.stream !in tree.roster(it) }
            since.forEach {
                assertTrue(
                    !held.holds(it.keyId),
                    "seed $seed: ${removed.name} holds a key from after its removal",
                )
            }
            removed.recovery?.let {
                assertNull(
                    head.keys(it.key),
                    "seed $seed: ${removed.name} holds the recovery key",
                )
            }
        }

        members.forEach {
            assertTrue(
                head.keys(it.recovery!!.key) != null,
                "seed $seed: ${it.name}'s recovery key doesn't open the head",
            )
        }
        for (device in members) {
            val own = world.made.filter { it.first === device }.map { it.second }
            own.dropLast(1).forEach {
                assertNotEquals(
                    true,
                    head.wrappedWith(it.key),
                    "seed $seed: ${device.name}'s replaced key is the library's",
                )
            }
        }

        // Nothing a member wrote was deleted by another device, but epochs and cards (and a
        // removal's tidying, which deletes its target's entry and copies).
        val deleted =
            world.deletedOthers.filter { id ->
                world.creator[id]?.let { it in writers && it.stream !in world.targeted } ==
                    true
            }
        assertTrue(deleted.isEmpty(), "seed $seed: a device deleted what a member wrote")
    }

    private companion object {
        const val SEEDS = 200
        const val DEVICES = 4
        const val STEPS = 60
        const val ROUNDS = 4

        /** One write in this many crashes, before or after it. */
        const val CRASH = 15

        val FINGERPRINTS = ('a'..'f').map { Fingerprint(it.toString().repeat(64)) }

        /** A passphrase's key with [salt], as scrypt would give one but at once: a hash of both. */
        fun fakeDerive(passphrase: Passphrase, salt: ByteArray): BackupKey =
            BackupKey(
                MessageDigest.getInstance("SHA-256").digest(passphrase.text.toByteArray() + salt),
                salt.copyOf(),
                BackupKey.LOG_N,
            )
    }
}
