// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.browse.search
import `in`.onpy.lightview.engine.media.places.PlaceLevel
import `in`.onpy.lightview.engine.media.places.placeLine
import `in`.onpy.lightview.engine.media.places.placesTable
import java.time.LocalDate
import java.time.Month
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderTest {
    private val seth = Filter.Person("p1")
    private val rose = Filter.Person("p2")
    private val bengaluru = Filter.Place("1277333")
    private val goa = Filter.Place("IN.33")
    private val kerala = Filter.Place("IN.13")
    private val vocabulary =
        Vocabulary.of(
            Names(
                listOf(
                    NamedPerson("p1", "Seth", 4),
                    NamedPerson("p2", "Rose", 4),
                    NamedPerson("p3", "Robin", 1),
                    NamedPerson("p4", "Robin", 5),
                    NamedPerson("p5", "Mark", 2),
                    NamedPerson("p6", "June", 3),
                ),
                listOf(
                    NamedPlace("1277333", PlaceLevel.City, "Bengaluru", listOf("Bangalore"), 40),
                    NamedPlace("IN", PlaceLevel.Country, "India", emptyList(), 90),
                    NamedPlace("IN.33", PlaceLevel.Region, "Goa", emptyList(), 9),
                    NamedPlace("IN.13", PlaceLevel.Region, "Kerala", emptyList(), 7),
                    NamedPlace("3448439", PlaceLevel.City, "São Paulo", emptyList(), 8),
                    NamedPlace("3169070", PlaceLevel.City, "Rome", emptyList(), 30),
                    NamedPlace("3911925", PlaceLevel.City, "La Paz", emptyList(), 5),
                    NamedPlace("1273294", PlaceLevel.City, "Delhi", emptyList(), 5),
                    NamedPlace("IN.07", PlaceLevel.Region, "Delhi", emptyList(), 50),
                ),
                emptyList(),
            ),
        )
    private val today = LocalDate.of(2026, 12, 8)

    private fun read(
        text: String,
        declined: Set<String> = emptySet(),
        taken: Set<Kind> = emptySet(),
        picks: Map<String, List<Filter>> = emptyMap(),
        vocabulary: Vocabulary = this.vocabulary,
    ) = Reader.read(text, ReadingContext(vocabulary, today, declined = declined, taken = taken, picks = picks))

    private fun values(text: String, taken: Set<Kind> = emptySet()) =
        read(text, taken = taken).chips.flatMap { it.clause.values }

    private fun only(text: String) = read(text).chips.single()

    @Test
    fun `part of a person's name and a district's other name fill their clauses`() {
        val reuben = NamedPerson("p1", "Reuben Stephen Noscrubs", 3)
        val kodagu = NamedPlace("IN.19.576", PlaceLevel.District, "Kodagu", listOf("Coorg"), 3)
        val library = Vocabulary.of(Names(listOf(reuben), listOf(kodagu), emptyList()))

        val reading = read("reuben in coorg", vocabulary = library)

        assertEquals(listOf(Filter.Person("p1"), Filter.Place("IN.19.576")), reading.chips.flatMap { it.clause.values })
        assertEquals("", reading.forNames)
        // A part that is a common word is that word.
        val walter = Vocabulary.of(Names(listOf(NamedPerson("p3", "Walter White", 4)), emptyList(), emptyList()))
        assertEquals(emptyList(), read("white dog", vocabulary = walter).chips)
        // Someone named just Reuben is who "reuben" means.
        val both = Vocabulary.of(Names(listOf(reuben, NamedPerson("p2", "Reuben", 2)), emptyList(), emptyList()))
        assertEquals(
            listOf<Filter>(Filter.Person("p2")),
            read("reuben", vocabulary = both)
                .chips
                .single()
                .clause.values,
        )
    }

    @Test
    fun `a camera fills from its make or model alone, never from a later word, and leaves its namesakes undecided`() {
        val cameras =
            listOf(
                CameraCount("Apple iPhone 12 Pro", 4),
                CameraCount("Google Pixel 9a", 9),
                CameraCount("Google Pixel 7", 2),
            )
        val library = Vocabulary.of(Names(emptyList(), emptyList(), cameras))

        fun camera(text: String) = read(text, vocabulary = library).chips.flatMap { it.clause.values }

        assertEquals(listOf<Filter>(Filter.Camera("Apple iPhone 12 Pro")), camera("iphone"))
        assertEquals(listOf<Filter>(Filter.Camera("Google Pixel 9a")), camera("pixel 9a"))
        assertEquals(emptyList(), camera("pro"))
        assertEquals(emptyList(), camera("apple pie"))
        val pixel = read("pixel", vocabulary = library).chips.single()
        assertEquals(Chip.State.Undecided, pixel.state)
        assertEquals(
            Clause(listOf(Filter.Camera("Google Pixel 9a"), Filter.Camera("Google Pixel 7"))),
            pixel.clause,
        )
    }

    @Test
    fun `two places of one name each say where they are`() {
        val paris = NamedPlace("2988507", PlaceLevel.City, "Paris", emptyList(), 9, within = "Île-de-France")
        val texas = NamedPlace("4717560", PlaceLevel.City, "Paris", emptyList(), 2, within = "Texas")
        val chip =
            read(
                "paris",
                vocabulary = Vocabulary.of(Names(emptyList(), listOf(paris, texas), emptyList())),
            ).chips.single()

        assertEquals(listOf("Paris · Île-de-France", "Paris · Texas"), chip.labels)
        assertEquals(Chip.State.Undecided, chip.state)
    }

    @Test
    fun `only a place's name after in, at or near steps up, never an ordinary word`() {
        val library =
            Vocabulary.of(
                Names(
                    emptyList(),
                    listOf(NamedPlace("IN.19", PlaceLevel.Region, "Karnataka", emptyList(), 3)),
                    emptyList(),
                ),
            )
        val karnataka = "19" to "Karnataka"
        val gazetteer =
            Gazetteer(
                placesTable(
                    placeLine(12, "Hampi", 15.335, 76.46, 2_800, region = karnataka),
                    placeLine(13, "Temple", 15.3, 76.4, 2_800, region = karnataka),
                ),
            )

        fun values(text: String) =
            Reader
                .read(
                    text,
                    ReadingContext(library, today, gazetteer = { gazetteer }),
                ).chips
                .flatMap { it.clause.values }

        assertEquals(listOf<Filter>(Filter.Place("IN.19")), values("trip to hampi"))
        assertEquals(emptyList(), values("hampi"))
        assertEquals(emptyList(), values("dancing hampi"))
        assertEquals(emptyList(), values("at temple"))
    }

    @Test
    fun `an accent typed as a combining mark stays in its word`() {
        assertEquals(listOf("sao", "paulo"), tokens("Sa\u0303o Paulo").map { it.key })
    }

    @Test
    fun `words that only ask for photos go, and the same words naming things stay`() {
        assertEquals("", read("show me pics of seth").forNames)
        assertEquals("dog show", read("dog show").forNames)
        assertEquals("photo booth", read("photo booth in bengaluru").forNames)
    }

    @Test
    fun `names fill their clauses and only the rest are words`() {
        val reading = read("Seth hiding in the grass in Bengaluru")
        assertEquals(listOf(seth, bengaluru), reading.chips.flatMap { it.clause.values })
        assertEquals("hiding in the grass", reading.forNames)
        assertFalse(reading.unsure)
    }

    @Test
    fun `an alternate name, a possessive and a typo still name the place or person`() {
        assertEquals(listOf<Filter>(bengaluru), values("bangalore"))
        assertEquals(listOf<Filter>(seth), values("seth's bike"))
        assertEquals(listOf<Filter>(bengaluru), values("bengaluro"))
        assertEquals(emptyList(), read("dog in the park").chips, "park is not Mark")
        assertEquals(emptyList(), read("kids at home").chips, "home is not Rome")
    }

    @Test
    fun `a name two people share picks neither, one undecided chip holds either`() {
        val chip = only("robin")
        assertEquals(Chip.State.Undecided, chip.state)
        assertEquals(Clause(listOf(Filter.Person("p4"), Filter.Person("p3")), Mode.Any), chip.clause)
        assertEquals(chip.clause.values, chip.candidates.map { it.value })
        // Which one, not whether, is in doubt: the words aren't searched as words too.
        val tushars = listOf(NamedPerson("t1", "Tushar Mehta", 9), NamedPerson("t2", "Tushar Rao", 2))
        assertFalse(
            read("tushar with candle", vocabulary = Vocabulary.of(Names(tushars, emptyList(), emptyList()))).unsure,
        )
    }

    @Test
    fun `the namesakes the owner picked are who the words mean`() {
        val one = read("robin", picks = mapOf("robin" to listOf(Filter.Person("p3")))).chips.single()
        assertEquals(Clause(Filter.Person("p3")), one.clause)
        assertEquals(Chip.State.Lit, one.state)

        val both = read("robin", picks = mapOf("robin" to listOf(Filter.Person("p3"), Filter.Person("p4"))))
        assertEquals(Clause(listOf(Filter.Person("p4"), Filter.Person("p3"))), both.chips.single().clause)
        assertEquals(Chip.State.Lit, both.chips.single().state)
    }

    @Test
    fun `a name that is also a word makes the reading unsure, and the model may still read it`() {
        val reading = read("rose garden")
        assertEquals(
            listOf<Filter>(rose),
            reading.chips
                .single()
                .clause.values,
        )
        assertTrue(reading.unsure)
        // Joined by "with", it is the person.
        assertFalse(read("dog with rose").unsure)
    }

    @Test
    fun `a month that is also a person's name is undecided between them, held as the person meanwhile`() {
        val june = read("june")
        val chip = june.chips.single()
        assertEquals(Chip.State.Undecided, chip.state)
        assertEquals(listOf<Filter>(Filter.Person("p6"), Filter.Month(Month.JUNE)), chip.candidates.map { it.value })
        assertEquals(Clause(Filter.Person("p6")), chip.clause)
        assertTrue(june.unsure)
        // With its year, or after "in", it is the date.
        assertEquals(Kind.Dates, only("june 2023").clause.kind)
        assertEquals(Clause(Filter.Month(Month.JUNE)), only("in june").clause)
        assertEquals(Chip.State.Lit, only("in june").state)
    }

    @Test
    fun `a month picked for a person's name is lit and holds though the words were taken back`() {
        val month = Filter.Month(Month.JUNE)
        val picked = read("june", picks = mapOf("june" to listOf(month))).chips.single()
        assertEquals(Clause(month), picked.clause)
        assertEquals(Chip.State.Lit, picked.state)

        val declined = read("june", declined = setOf("june"), picks = mapOf("june" to listOf(month)))
        assertEquals(Clause(month), declined.chips.single().clause)
        assertEquals(emptySet(), declined.declined)
    }

    @Test
    fun `or joins two values of one kind into one clause holding either`() {
        assertEquals(Clause(listOf(goa, kerala), Mode.Any), only("goa or kerala").clause)
        assertEquals("", read("goa or kerala").forNames)
        // People joined by "and" are each asked for.
        assertEquals(2, read("seth and rose").chips.size)
    }

    @Test
    fun `not before a value excludes it, and before a word counts against it`() {
        val reading = read("beach not screenshots")
        assertEquals(Clause(Filter.Type(MediaType.Screenshot), Mode.None), reading.chips.single().clause)
        assertEquals("beach", reading.forNames)
        assertEquals(Clause(seth, Mode.None), only("without seth").clause)
        // A place set by hand doesn't stop the words excluding one.
        assertEquals(
            Mode.None,
            read("not in goa", taken = setOf(Kind.Place))
                .chips
                .single()
                .clause.mode,
        )
        val dogs = read("beach not dogs")
        assertEquals("dogs", dogs.against)
        assertEquals("beach", dogs.forNames)
    }

    @Test
    fun `dates in words fill the dates`() {
        fun dates(text: String) = only(text).clause.values.single()
        assertEquals(Filter.Days(LocalDate.of(2023, 1, 1), LocalDate.of(2023, 12, 31)), dates("2023"))
        assertEquals(Filter.Days(LocalDate.of(2019, 1, 1), LocalDate.of(2021, 12, 31)), dates("2019-2021"))
        assertEquals(Filter.Days(LocalDate.of(1990, 1, 1), LocalDate.of(1999, 12, 31)), dates("the 90s"))
        assertEquals(Filter.Days(LocalDate.of(1990, 1, 1), LocalDate.of(1999, 12, 31)), dates("1990's"))
        assertEquals(Filter.Days(LocalDate.of(2022, 3, 1), LocalDate.of(2022, 3, 31)), dates("march 2022"))
        assertEquals(Filter.Days(LocalDate.of(2023, 12, 1), LocalDate.of(2023, 12, 31)), dates("2023 december"))
        assertEquals(Filter.Days(LocalDate.of(2025, 12, 1), LocalDate.of(2025, 12, 31)), dates("last december"))
        assertEquals(Filter.Days(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31)), dates("last year"))
        assertEquals(Filter.Days(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31)), dates("2 years ago"))
        // Alone, "may" is a word.
        assertEquals(emptyList(), read("may").chips)
    }

    @Test
    fun `a reading taken back stays words while they hold it, and a kind set by hand isn't filled again`() {
        val declined = read("seth in bengaluru", declined = setOf("bengaluru"))
        assertEquals(listOf<Filter>(seth), declined.chips.flatMap { it.clause.values })
        assertEquals("bengaluru", declined.forNames)
        assertEquals(emptyList(), read("last summer", declined = setOf("last summer")).chips)
        assertEquals(emptyList(), read("goa or kerala", declined = setOf("goa or kerala")).chips)
        val respelled = read("São Paulo beach", declined = setOf("sao paulo", "goa"))
        assertEquals(emptyList(), respelled.chips)
        assertEquals(setOf("sao paulo"), respelled.declined)

        assertEquals(listOf<Filter>(seth), values("seth in bengaluru", taken = setOf(Kind.Place)))
        // A person typed beside one set by hand is asked for too.
        assertEquals(listOf<Filter>(seth), values("seth", taken = setOf(Kind.Person)))
    }

    @Test
    fun `one place fills the place, and a second stays words`() {
        val reading = read("bengaluru india")
        assertEquals(listOf<Filter>(bengaluru), reading.chips.flatMap { it.clause.values })
        assertEquals("india", reading.forNames)
    }

    @Test
    fun `seasons and a month alone fill dates that come back each year`() {
        assertEquals(Filter.Season(Season.Summer, 2026), values("last summer").single())
        assertEquals(Filter.Season(Season.Winter, 2022), values("2022 winter").single())
        assertEquals(Filter.Season(Season.Autumn, 2025), values("autumn last year").single())
        assertEquals(Filter.Month(Month.DECEMBER), values("december").single())
        assertEquals(Filter.Month(Month.MAY), values("in may").single())
        assertEquals(Filter.Season(Season.Winter, 2026), values("this winter").single())
    }

    @Test
    fun `a name may start with a short word, and a city wins over its region`() {
        assertEquals(listOf<Filter>(Filter.Place("3911925")), only("market in la paz").clause.values)
        assertEquals(listOf<Filter>(Filter.Place("1273294")), only("delhi").clause.values)
    }
}
