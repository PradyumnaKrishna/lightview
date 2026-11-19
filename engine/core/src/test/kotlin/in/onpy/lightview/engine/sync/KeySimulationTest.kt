// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.source.SourceException
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.ClockTime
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
 * - a removed device holds no key from its removal on (but what a recovery key it was given
 *   opens), nor the recovery key that opens the head;
 * - every member's recovery key opens the head, and none a device replaced with a later one of its own;
 * - nothing a member wrote is deleted by another device, but epochs superseded.
 *
 * A device removed may turn hostile, and is then never given the key again: it deletes
 * epochs, writes cards for made-up devices at epochs whose key it kept, and forks at those
 * epochs, as itself or a made-up device, removing members, dated ahead of every ask and
 * with the smallest of several IDs. Members never take an epoch it wrote then, and it holds
 * no key from its removal on (a fork at the genesis, where cards may author, is a residual
 * risk of the move to epochs, and left out). Over all seeds,
 * forks, publishing again on a fork's winner, uploads resumed after a crash, collection, two
 * key intents pending at once and a deleted epoch put back each happen.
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

        val forged = mutableSetOf<String>()

        val uploaded = mutableSetOf<String>()
        val last = mutableMapOf<Device, String>()

        val devices = List(DEVICES) { Device("device-$it", this) }

        /** In half the seeds, a device removed only once it has kept a few epochs' keys, to turn with them. */
        val turning = devices.last().takeIf { random.nextBoolean() }

        fun epochs() = drive.list(Epoch.PREFIX).count { Epoch.isEpoch(it.name) }

        fun draw(): NewPassphrase =
            Passphrase.random().let { NewPassphrase(fakeDerive(it, ByteArray(16).also(random::nextBytes)), it) }
    }

    private inner class Faulty(private val world: World, private val device: Device) : AppData by world.drive {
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

        override fun isEmpty(except: String) = reach().let { drive.isEmpty(except) }

        override fun startToken() = reach().let { drive.startToken() }

        override fun changes(token: String) = reach().let { drive.changes(token) }

        override fun file(id: String) = reach().let { drive.file(id) }

        override fun read(id: String, most: Long) = reach().let { drive.read(id, most) }

        override fun create(
            name: String,
            bytes: ByteArray,
            properties: Map<String, String>,
            sent: (bytes: Long) -> Unit,
        ): String {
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
            if (Epoch.isEpoch(name)) saw(Epoch.parse(name, bytes)!!)
            return write { drive.create(name, bytes, properties, sent).also { world.creator[it] = device } }
        }

        private fun saw(epoch: Epoch) {
            val parsed =
                drive.list(Epoch.PREFIX).mapNotNull { f ->
                    drive.read(f.id, Epoch.MOST)?.let { Epoch.parse(f.name, it) }
                }
            if (!world.uploaded.add(epoch.name)) coverage.add("resumed")
            if (parsed.any { it.parent == epoch.parent && it.id != epoch.id }) coverage.add("fork")
            val tree = parsed.associateBy { it.id }
            val before = world.last[device]
            // Its last epoch is no parent of this one's: that one lost, and this publishes it again.
            if (before != null && epoch.parent in tree &&
                generateSequence(epoch.parent) { tree[it]?.parent }.none { it == before }
            ) {
                coverage.add("rebased")
            }
            world.last[device] = epoch.id
        }

        override fun create(
            name: String,
            content: File,
            properties: Map<String, String>,
            sent: (bytes: Long) -> Unit,
        ) = write { drive.create(name, content, properties, sent).also { world.creator[it] = device } }

        override fun update(id: String, bytes: ByteArray, properties: Map<String, String>) =
            write { drive.update(id, bytes, properties) }

        override fun setProperties(id: String, properties: Map<String, String>) =
            write { drive.setProperties(id, properties) }

        override fun delete(id: String) =
            write {
                val others = world.creator[id]?.let { it !== device } == true
                val name = drive.file(id)?.name
                if (others && name?.startsWith(Epoch.PREFIX) == false) world.deletedOthers += id
                if (name != null && Epoch.isEpoch(name)) coverage.add("collected")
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

        /** Removed, and turned against the library: the user never gives it the key again. */
        var hostile = false

        /** Every recovery key the user gave this device, or it drew: any epoch one opens, it may hold. */
        val given = mutableSetOf<Passphrase>()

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
                if (asked.list.count { it !is KeyIntent.TurnOn } > 1) coverage.add("two intents")
                val report = keys().run(join = !needsKey)
                problem = report.problem
                if (problem is SyncProblem.Rollback) coverage.add("put back")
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
            passphrase?.let(given::add)
            needsKey = false
        }

        fun remove(target: String) {
            if (asked.list.any { it is KeyIntent.Remove && it.stream == target } || target == stream) return
            val key = world.draw()
            world.made += this to key
            given += key.passphrase!!
            world.targeted += target
            asked.add { KeyIntent.Remove(it, target, key, user.clockNow()) }
        }

        fun changeKey() {
            val key = world.draw()
            recovery = key
            world.made += this to key
            given += key.passphrase!!
            asked.add { KeyIntent.ChangeKey(it, key, user.clockNow()) }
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

    /** What happened over the seeds run, so the invariants are known to have been put to the test. */
    private val coverage = mutableSetOf<String>()

    @Test
    fun `members agree on the head and read each other, removed devices read nothing new`() {
        // One seed alone: LIGHTVIEW_SEED=51 ./gradlew :engine:core:test --tests '*KeySimulationTest*'
        val only = System.getenv("LIGHTVIEW_SEED")?.toInt()
        (only?.let { listOf(it) } ?: (0 until SEEDS)).forEach(::simulate)
        if (only == null) {
            assertEquals(
                setOf("fork", "rebased", "resumed", "collected", "two intents", "hostile", "put back", "forged fork"),
                coverage,
            )
        }
    }

    private fun simulate(seed: Int) {
        val world = World(seed)
        val (first) = world.devices
        first.recovery =
            world.draw().also {
                world.made += first to it
                first.given += it.passphrase!!
            }
        first.turnOn(null)
        repeat(STEPS) {
            world.clock.advance(Duration.ofSeconds(world.random.nextLong(1, 600)))
            act(world, world.devices.random(world.random))
        }
        turn(world)
        settle(world, seed)
    }

    private fun act(world: World, device: Device) {
        val random = world.random
        if (device.stream in world.targeted && device.member == null && device.membership?.head != null &&
            random.nextBoolean()
        ) {
            return attack(world, device)
        }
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
                if (!device.hostile && (device.membership == null || device.problem == SyncProblem.KeyChanged)) {
                    device.turnOn(ownerKey(world))
                }
            }

            7 -> {
                world.devices
                    .filter { it.stream.isNotEmpty() && (it !== world.turning || world.epochs() >= TURNS_AFTER) }
                    .randomOrNull(random)
                    ?.let { if (device.membership != null) device.remove(it.stream) }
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

    /**
     * Device [d], removed, against the library: deletes an epoch, or, at an epoch past the
     * genesis whose key it kept, writes a card for a made-up device or forks there.
     */
    private fun attack(world: World, d: Device) {
        val random = world.random
        val m = d.membership!!
        d.hostile = true
        coverage.add("hostile")
        val files = world.drive.list(Epoch.PREFIX).filter { Epoch.isEpoch(it.name) }
        val way = random.nextInt(4)
        if (way == 0) {
            files.randomOrNull(random)?.let { world.drive.delete(it.id) }
            return
        }
        val epochs = files.mapNotNull { f -> world.drive.read(f.id, Epoch.MOST)?.let { Epoch.parse(f.name, it) } }
        val held = epochs.filter { it.parent != null && m.key.holds(it.keyId) }.randomOrNull(random) ?: return
        val made = DeviceKeys.random()
        val stream = if (way == 3) d.stream else "forged-${random.nextInt()}"
        val signer = if (way == 3) m.device!! else made
        if (way != 3) EpochCard.write(world.drive, m.key.current(held.keyId), held, stream, signer)
        if (way == 1) return
        val members = held.members + Member(stream, signer.signKey, signer.boxKey)
        val removed =
            held.members
                .map { it.stream }
                .filter { it != stream && random.nextBoolean() }
                .toSet()
        val fork =
            List(4) {
                Epoch.make(
                    held,
                    stream,
                    signer,
                    m.key.current(held.keyId).rotated(),
                    world.draw(),
                    ClockTime(Long.MAX_VALUE / 2, 0),
                    removed,
                    members,
                )
            }.minBy { it.id }
        if (way == 2 && epochs.any { it.parent == held.id && it.id > fork.id }) coverage.add("forged fork")
        world.forged += fork.id
        world.drive.create(fork.name, fork.bytes)
    }

    private fun turn(world: World) {
        val t =
            world.turning?.takeIf {
                it.member != null && it.membership!!
                    .key.generations.size > 1
            } ?: return
        val remover = world.devices.firstOrNull { it !== t && it.member != null } ?: return
        remover.remove(t.stream)
        remover.runKeys()
        t.runKeys()
        if (t.member == null) repeat(ATTACKS) { attack(world, t) }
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
        assertTrue(
            tree.chain.none { it.id in world.forged },
            "seed $seed: members took an epoch a hostile device wrote",
        )
        world.devices.filter { it.hostile }.forEach {
            assertTrue(it.stream !in roster, "seed $seed: hostile ${it.name} is a member")
        }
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
            // Epochs since it was last a member, but those a recovery key it was given opens
            // (the genesis, to a device that joined with the keyring's but wrote no card there).
            val since =
                tree.chain.takeWhile { removed.stream !in tree.roster(it) }.filter { e ->
                    removed.given.none { e.keys(fakeDerive(it, e.salt)) != null }
                }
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

        const val ATTACKS = 6

        /** Epochs in Drive before the turning device may be removed. */
        const val TURNS_AFTER = 4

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
