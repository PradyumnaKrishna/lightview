// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The phone's time zone, read at each use so calendar days follow a change. */
fun interface ZoneSource {
    fun zone(): ZoneId
}

/** A monotonic clock, in milliseconds. */
fun interface ElapsedTime {
    fun millis(): Long
}

/** Calendar days in the zone at the time of use, so "today" follows the phone across a zone change. */
internal class Today(private val clock: Clock, private val zone: ZoneSource = ZoneSource { clock.zone }) {
    fun instant(): Instant = clock.instant()

    fun date(): LocalDate = LocalDate.now(clock.withZone(zone.zone()))

    fun dateTime(): LocalDateTime = LocalDateTime.now(clock.withZone(zone.zone()))

    fun nextMidnight(): Instant {
        val zone = zone.zone()
        return LocalDate
            .now(clock.withZone(zone))
            .plusDays(1)
            .atStartOfDay(zone)
            .toInstant()
    }
}
