// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

import kotlinx.coroutines.CoroutineDispatcher
import java.time.Clock
import kotlin.time.TimeSource

/**
 * What every part of the engine uses. [zone] is read at each use, so calendar days follow a zone change.
 *
 * @property io where blocking reads and writes run: the platform's IO dispatcher, a test's own in tests.
 */
class Basics(
    val clock: Clock,
    val zone: ZoneSource,
    val elapsed: TimeSource.WithComparableMarks,
    val log: Logger,
    val io: CoroutineDispatcher,
)
