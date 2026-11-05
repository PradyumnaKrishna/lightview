// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import java.io.File
import java.net.InetSocketAddress

/**
 * Serves [FakeDrive] over a local folder for the app on the emulator, which reaches the
 * host at 10.0.2.2 (`tools/fakedrive.sh`). My Drive is the folder; the token is "token".
 */
fun main(args: Array<String>) {
    val folder = File(args.getOrElse(0) { error("Usage: FakeDriveMain <folder> [port]") })
    val port = args.getOrNull(1)?.toInt() ?: PORT
    FakeDrive(folder, pageSize = 100, address = InetSocketAddress("0.0.0.0", port))
    println("Fake Drive over $folder on port $port; on the emulator: http://10.0.2.2:$port/drive/v3")
    Thread.currentThread().join()
}

private const val PORT = 8123
