// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.sync

import app.cash.sqldelight.db.QueryResult
import `in`.onpy.lightview.engine.MutableClock
import `in`.onpy.lightview.engine.TestCatalog
import `in`.onpy.lightview.engine.backup.BackupKey
import `in`.onpy.lightview.engine.backup.Passphrase
import `in`.onpy.lightview.engine.testUser
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.UserData
import java.time.Duration
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Once every device has synced the rest, they must agree on the library, and each catalog
 * must be exactly the projection of its fold. A crash between `user.db` and the catalog is a restart.
 */
class FolderSimulationTest {
    private inner class Device(name: String, private val drive: FakeAppData, private val clock: MutableClock) {
        val user = testUser()
        val catalog = TestCatalog()
        var choices = UserData(user, catalog.db, clock).also { it.syncMirror() }
        private val joined =
            assertIs<Joined.Ready>(
                joinLibrary(drive, kept = KEY, passphrase = null, startWith = KEY),
            )
        private val store = SyncStore(user)
        private val info = DeviceInfo(name, name, "test")
        private val sync get() = ChoiceSync(drive, joined.key, choices, store, info, clock)

        fun sync() {
            sync.run()
        }

        fun restart() {
            choices = UserData(user, catalog.db, clock).also { it.syncMirror() }
        }

        fun projected(): Set<List<Any>> =
            catalog.db.librarySourceQueries
                .all()
                .executeAsList()
                .filter { it.kind == KIND }
                .mapTo(mutableSetOf()) { row ->
                    listOf(
                        row.root,
                        row.display_name,
                        catalog.db.librarySourceQueries
                            .skippedPaths(row.id)
                            .executeAsList()
                            .toSet(),
                        excludedIn(row.id),
                    )
                }

        private fun excludedIn(source: Long): Set<String> =
            catalog.driver
                .executeQuery(
                    null,
                    "SELECT dir_id FROM excluded_dir WHERE source_id = ?",
                    { cursor ->
                        val dirs = mutableSetOf<String>()
                        while (cursor.next().value) dirs += cursor.getString(0)!!
                        QueryResult.Value(dirs)
                    },
                    1,
                ) { bindLong(0, source) }
                .value
    }

    @Test
    fun `folders converge on every device, and each catalog is its fold's projection`() {
        repeat(SEEDS) { seed -> simulate(seed) }
    }

    private fun simulate(seed: Int) {
        val random = Random(seed)
        val clock = MutableClock()
        val drive = FakeAppData()
        val devices = List(DEVICES) { Device("device-$it", drive, clock) }
        repeat(STEPS) {
            clock.advance(Duration.ofSeconds(random.nextLong(1, 120)))
            act(devices.random(random), random)
        }
        repeat(2) { devices.forEach { it.sync() } }

        val library = devices.map { d -> d.choices.folded().let { it.library to it.excluded } }
        assertEquals(1, library.toSet().size, "seed $seed: the devices disagree on the library")
        for (device in devices) {
            val fold = device.choices.folded()
            val expected =
                fold.shown.mapTo(mutableSetOf()) { key ->
                    val folder = fold.library.getValue(key)
                    listOf(folder.root, folder.name, fold.skippedIn(key), fold.excluded[key].orEmpty())
                }
            assertEquals(expected, device.projected(), "seed $seed: a catalog is not its fold's projection")
        }
    }

    private fun act(device: Device, random: Random) {
        val inLibrary = device.choices.libraryFolders()
        val key = inLibrary.randomOrNull(random)?.key
        val choices = device.choices
        when (random.nextInt(10)) {
            0 -> choices.addFolder(KIND, ROOTS.random(random), "Folder ${random.nextInt(100)}", cryptCheck = null)
            1 -> key?.let { choices.renameFolder(it, AlbumName.parse("Name ${random.nextInt(100)}")!!) }
            2 -> key?.let { choices.removeFolder(it, fromLibrary = random.nextBoolean()) }
            3 -> key?.let { choices.showFolder(it) }
            4 -> key?.let { choices.skipHere(it, PATHS.random(random), random.nextBoolean()) }
            5 -> key?.let { choices.excludeEverywhere(it, DIRS.random(random), random.nextBoolean()) }
            6 -> key?.let { choices.reconnectFolder(it, KIND, ROOTS.random(random), cryptCheck = null) }
            7 -> device.restart()
            else -> device.sync()
        }
    }

    private companion object {
        const val SEEDS = 200
        const val DEVICES = 3
        const val STEPS = 40
        const val KIND = "fake"

        // Derived once: scrypt per device would take most of the run.
        val KEY = BackupKey.derive(Passphrase.parse("123456789012345678901234567890")!!)
        val ROOTS = (1..5).map { "folder-$it" }
        val PATHS = listOf("a", "b", "a/c")
        val DIRS = listOf("x", "y")
    }
}
