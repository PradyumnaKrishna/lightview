// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive
import java.io.File
import java.net.InetSocketAddress

/**
 * Serves [FakeDrive] over a local folder for a debug build (`tools/fakedrive.sh`): the emulator
 * reaches the host at 10.0.2.2, a device at 127.0.0.1 through adb reverse. My Drive is the
 * folder; the token is "token". What its own "Shared with me" and "Shared drives" folders hold is shared so.
 */
fun main(args: Array<String>) {
    val folder = File(args.getOrElse(0) { error("Usage: FakeDriveMain <folder> [port]") })
    val port = args.getOrNull(1)?.toInt() ?: PORT
    FakeDrive(folder, pageSize = 100, address = InetSocketAddress("0.0.0.0", port)).apply {
        sharedWithMe = foldersIn(folder, "Shared with me")
        sharedDrives = foldersIn(folder, "Shared drives")
    }
    println("Fake Drive over $folder on port $port")
    println("  emulator: http://10.0.2.2:$port/drive/v3, device (adb reverse): http://127.0.0.1:$port/drive/v3")
    Thread.currentThread().join()
}

private fun foldersIn(folder: File, name: String): List<String> =
    folder
        .resolve(name)
        .listFiles { file -> file.isDirectory }
        .orEmpty()
        .map { "$name/${it.name}" }

private const val PORT = 8123
