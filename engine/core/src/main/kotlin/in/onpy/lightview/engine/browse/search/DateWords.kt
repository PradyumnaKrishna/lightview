// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** Dates typed in words, spanning [length] tokens. */
internal data class DateWords(val filter: Filter, val length: Int)

private val YEAR = Regex("(19|20)\\d\\d")
private val DECADE = Regex("(?:(19|20)?(\\d)0)s")
private val APOSTROPHE_DECADE = Regex("(?:\\d{2}|\\d{4})['’]s")
private val RANGE_WORDS = setOf("to", "until", "till", "through")
private val DASHES = setOf("-", "–", "—")

private val MONTHS: Map<String, Month> =
    Month.entries
        .flatMap { m ->
            val name = m.name.lowercase()
            listOf(name to m, name.take(3) to m) + if (m == Month.SEPTEMBER) listOf("sept" to m) else emptyList()
        }.toMap()

/** A month alone that is as likely a word: a month only after one of [DATE_LEADS]. */
private val WORDLIKE_MONTHS = setOf("may", "march")

private val NUMBERS = mapOf("a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5)

private val UNITS =
    mapOf(
        "day" to ChronoUnit.DAYS,
        "week" to ChronoUnit.WEEKS,
        "month" to ChronoUnit.MONTHS,
        "year" to ChronoUnit.YEARS,
    )

private val SEASON_WORDS = Season.entries.associateBy { it.name.lowercase() } + ("fall" to Season.Autumn)

/**
 * The dates the tokens from [at] name, longest first: years and ranges of them ("2019 to 2021",
 * "2019-2021"), decades ("the 90s"), a month with its year ("march 2022"), days, weeks, months and
 * years relative to [today] ("yesterday", "last year", "2 years ago"), and dates that come back each
 * year: seasons as they fall where each photo was taken ("last summer", "summer last year"), and a
 * month alone ("december") or the last or this one ("last december"). [home] is the phone's region,
 * for which summer was the last one. Dates joined to another word without a space stay words: a
 * file name's "img_2023" is no year.
 */
internal fun dateWords(tokens: List<Token>, at: Int, today: LocalDate, home: String? = null): DateWords? =
    readDate(tokens, at, today, home)?.takeUnless { joined(tokens, at - 1) || joined(tokens, at + it.length - 1) }

private val JOINERS = Regex("[_.\\-]+")

/** Whether the tokens at [before] and after it are one word to the eye, as in "img_2023". */
private fun joined(tokens: List<Token>, before: Int) =
    before >= 0 && before + 1 < tokens.size && JOINERS.matches(tokens[before + 1].gapBefore)

private fun readDate(tokens: List<Token>, at: Int, today: LocalDate, home: String?): DateWords? {
    val first = tokens.key(at)
    if (first.isEmpty()) return null
    season(tokens, at, today, home)?.let { return it }
    // "1990's" and "90's" are decades too, though the possessive's apostrophe leaves the key "1990".
    val decade = tokens[at].raw.let { if (APOSTROPHE_DECADE.matches(it)) it.filter(Char::isDigit) + "s" else first }
    DECADE.matchEntire(decade)?.let { m ->
        val century = m.groupValues[1].ifEmpty { if (m.groupValues[2].toInt() >= 3) "19" else "20" }
        val start = "$century${m.groupValues[2]}0".toInt()
        return years(start, start + 9, 1)
    }
    val next = tokens.key(at + 1)
    if (YEAR.matches(first)) {
        val year = first.toInt()
        // "2019 to 2021", or "2019-2021", whose dash the tokens drop.
        if (next in RANGE_WORDS && YEAR.matches(tokens.key(at + 2))) return years(year, tokens.key(at + 2).toInt(), 3)
        if (YEAR.matches(next) && tokens[at + 1].gapBefore.trim() in DASHES) {
            return years(year, next.toInt(), 2)
        }
        MONTHS[next]?.let { return month(year, it, 2) }
        if (next != "this" && next != "last") {
            season(tokens, at + 1, today, home)?.let { s ->
                val season = s.filter as Filter.Season
                if (season.year == null) return DateWords(season.copy(year = year), s.length + 1)
            }
        }
        return years(year, year, 1)
    }
    MONTHS[first]?.let { month ->
        if (YEAR.matches(next)) return month(next.toInt(), month, 2)
        return if (first !in WORDLIKE_MONTHS ||
            tokens.key(at - 1) in DATE_LEADS
        ) {
            DateWords(Filter.Month(month), 1)
        } else {
            null
        }
    }
    when (first) {
        "today" -> {
            return period(today, ChronoUnit.DAYS, 0, 1)
        }

        "yesterday" -> {
            return period(today, ChronoUnit.DAYS, 1, 1)
        }

        "this", "last" -> {
            val back = if (first == "last") 1L else 0L
            UNITS[next]?.takeIf { it != ChronoUnit.DAYS }?.let { return period(today, it, back, 2) }
            // "last december": the latest one already over; "this december": this year's.
            return MONTHS[next]?.let { month ->
                month(if (first == "this" || month < today.month) today.year else today.year - 1, month, 2)
            }
        }
    }
    val count = (first.toIntOrNull() ?: NUMBERS[first])?.takeIf { it in 1..200 } ?: return null
    if (tokens.key(at + 2) != "ago") return null
    return UNITS[next.removeSuffix("s")]?.let { period(today, it, count.toLong(), 3) }
}

/** The day, week (from Monday), month or year holding [today], or the one [back] of them before. */
private fun period(today: LocalDate, unit: ChronoUnit, back: Long, length: Int): DateWords {
    val start =
        when (unit) {
            ChronoUnit.DAYS -> today
            ChronoUnit.WEEKS -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            ChronoUnit.MONTHS -> today.withDayOfMonth(1)
            else -> today.withDayOfYear(1)
        }.minus(back, unit)
    return DateWords(Filter.Days(start, start.plus(1, unit).minusDays(1)), length)
}

private fun month(year: Int, month: Month, length: Int): DateWords {
    val start = LocalDate.of(year, month, 1)
    return DateWords(Filter.Days(start, start.with(TemporalAdjusters.lastDayOfMonth())), length)
}

private fun years(from: Int, to: Int, length: Int) =
    DateWords(Filter.Days(LocalDate.of(minOf(from, to), 1, 1), LocalDate.of(maxOf(from, to), 12, 31)), length)

/** A season, maybe after "this" or "last", maybe with its year ("summer 2019", "winter last year"). */
private fun season(tokens: List<Token>, at: Int, today: LocalDate, home: String?): DateWords? {
    val relative = tokens.key(at).takeIf { it == "this" || it == "last" }
    val start = if (relative != null) at + 1 else at
    val season = SEASON_WORDS[tokens.key(start)] ?: return null
    val after = tokens.key(start + 1)
    val yearWords = after.takeIf { (it == "this" || it == "last") && tokens.key(start + 2) == "year" }
    val months = seasonMonths(season, climate(null, home))
    val (year, length) =
        when {
            relative == "this" -> (if (today.month in months) seasonYear(today, months) else today.year) to 1
            relative == "last" -> lastEnded(months, today) to 1
            yearWords != null -> today.year - (if (yearWords == "last") 1 else 0) to 3
            YEAR.matches(after) -> after.toInt() to 2
            else -> null to 1
        }
    return DateWords(Filter.Season(season, year), start - at + length)
}

/** The year of the latest such season, of [months], that ended before [today]. */
private fun lastEnded(months: List<Month>, today: LocalDate): Int {
    if (months.isEmpty()) return today.year - 1
    for (year in today.year downTo today.year - 2) {
        val first = LocalDate.of(year, months.first(), 1)
        if (first.plusMonths(months.size.toLong()).minusDays(1) < today) return year
    }
    return today.year - 1
}
