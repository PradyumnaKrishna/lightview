// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import java.time.LocalDate
import java.time.Month

/**
 * Whether a photo falls in [season], as it falls where the photo was taken: by its country, else
 * its latitude's hemisphere; [home], the phone's region, for a photo with neither.
 */
internal class SeasonMatcher(private val season: Filter.Season, private val home: String?) {
    fun holds(date: LocalDate, latitude: Double?, country: String?): Boolean {
        val months = seasonMonths(season.season, climate(latitude, country ?: home.takeIf { latitude == null }))
        return date.month in months && (season.year == null || seasonYear(date, months) == season.year)
    }
}

internal enum class Climate { North, South, SouthAsia }

/** Where the seasons are the Indian subcontinent's own: summer before the monsoon, then winter. */
private val SOUTH_ASIA = setOf("IN", "PK", "BD", "NP", "LK", "BT", "MV")

/** Countries wholly or mostly south of the equator, for a photo without a position. */
private val SOUTHERN =
    setOf("AU", "NZ", "AR", "CL", "UY", "PY", "ZA", "NA", "BW", "LS", "SZ", "MZ", "MG", "ZW", "ZM", "BR", "BO", "PE")

internal fun climate(latitude: Double?, country: String?): Climate =
    when {
        country in SOUTH_ASIA -> Climate.SouthAsia
        latitude != null -> if (latitude < 0) Climate.South else Climate.North
        country in SOUTHERN -> Climate.South
        else -> Climate.North
    }

/** In order from the season's first month; empty for a season the climate doesn't have. */
internal fun seasonMonths(season: Season, climate: Climate): List<Month> =
    SEASON_MONTHS.getValue(climate)[season].orEmpty()

private val SEASON_MONTHS: Map<Climate, Map<Season, List<Month>>> =
    run {
        val north =
            mapOf(
                Season.Spring to listOf(3, 4, 5),
                Season.Summer to listOf(6, 7, 8),
                Season.Autumn to listOf(9, 10, 11),
                Season.Winter to listOf(12, 1, 2),
            )
        mapOf(
            Climate.North to north,
            Climate.South to north.mapValues { (_, months) -> months.map { (it + 5) % 12 + 1 } },
            // As people there say: hot before the rains, the monsoon, then a cool winter.
            Climate.SouthAsia to
                mapOf(
                    Season.Spring to listOf(2, 3),
                    Season.Summer to listOf(3, 4, 5, 6),
                    Season.Monsoon to listOf(7, 8, 9),
                    Season.Autumn to listOf(10, 11),
                    Season.Winter to listOf(11, 12, 1, 2),
                ),
        ).mapValues { (_, seasons) -> seasons.mapValues { (_, months) -> months.map(Month::of) } }
    }

/** The year a season holding [date] started in: January's winter is the last year's. */
internal fun seasonYear(date: LocalDate, months: List<Month>): Int =
    if (months.isNotEmpty() && date.month.value < months.first().value) date.year - 1 else date.year
