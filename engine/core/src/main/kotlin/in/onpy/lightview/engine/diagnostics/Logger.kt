// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.diagnostics

/** Lines reach the diagnostics the user shares, so they name no file, folder or device; [debug] does not. */
interface Logger {
    fun debug(message: String)

    fun info(message: String)

    fun warn(message: String)

    fun error(message: String, error: Throwable)

    companion object {
        val None: Logger =
            object : Logger {
                override fun debug(message: String) {}

                override fun info(message: String) {}

                override fun warn(message: String) {}

                override fun error(message: String, error: Throwable) {}
            }
    }
}
