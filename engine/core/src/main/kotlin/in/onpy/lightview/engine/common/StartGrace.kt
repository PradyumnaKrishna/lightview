// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

import kotlin.time.Duration.Companion.seconds

/**
 * How long the process's own work waits after it starts: run at once, it took the CPU and the
 * catalog from the app's first screen and made its queries several times slower.
 */
val START_GRACE = 3.seconds
