// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.work

import java.io.File
import java.io.IOException

/**
 * A background job is held to the little cores while `availableProcessors()` still counts them
 * all. [cores] comes from `/proc/self/status`, as a cpuset's `cpus` file isn't readable on every
 * phone. Null off Android or when unreadable. It changes as the app comes and goes: read it fresh.
 */
data class Placement(val cpuset: String?, val cores: Int? = null) {
    /** Whether a thread may spin waiting for work; also true off Android, where nothing is known. */
    val inFront: Boolean
        get() = cpuset == null || cpuset == "/" || cpuset.endsWith("top-app") || cpuset.endsWith("foreground")

    fun threads(most: Int): Int = minOf(most, cores ?: most)

    override fun toString() = "cpuset ${cpuset ?: "unknown"}, cores ${cores ?: "unknown"}"

    companion object {
        fun current(): Placement =
            Placement(
                read("/proc/self/cpuset")?.trim()?.ifEmpty { null },
                read("/proc/self/status")
                    ?.lineSequence()
                    ?.firstOrNull { it.startsWith(ALLOWED) }
                    ?.let { cpuCount(it.removePrefix(ALLOWED)) },
            )

        /** Counts a kernel CPU list (`0-4,6-7`); null when it isn't one. */
        fun cpuCount(list: String): Int? {
            var count = 0
            for (part in list.trim().split(',')) {
                val bounds = part.split('-').map { it.trim().toIntOrNull() ?: return null }
                count +=
                    when (bounds.size) {
                        1 -> 1
                        2 -> (bounds[1] - bounds[0] + 1).takeIf { it > 0 } ?: return null
                        else -> return null
                    }
            }
            return count
        }

        private const val ALLOWED = "Cpus_allowed_list:"

        private fun read(path: String): String? =
            try {
                File(path).takeIf { it.isFile }?.readText()
            } catch (e: IOException) {
                null
            }
    }
}
