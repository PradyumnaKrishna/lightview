// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.util.Log
import `in`.onpy.lightview.engine.browse.search.Chip
import `in`.onpy.lightview.engine.browse.search.Clause
import `in`.onpy.lightview.engine.browse.search.Filter
import `in`.onpy.lightview.engine.browse.search.MediaType
import `in`.onpy.lightview.engine.browse.search.Mode
import `in`.onpy.lightview.engine.browse.search.PhotoCollection
import `in`.onpy.lightview.engine.browse.search.PhotoStatus
import `in`.onpy.lightview.engine.browse.search.SearchAnswer
import `in`.onpy.lightview.engine.browse.search.SearchRequest
import `in`.onpy.lightview.engine.browse.search.Season
import `in`.onpy.lightview.engine.browse.timeline.ItemQuery
import `in`.onpy.lightview.engine.system.diagnostics.LogFile
import `in`.onpy.lightview.host.search.CameraCountMessage
import `in`.onpy.lightview.host.search.CameraFilterMessage
import `in`.onpy.lightview.host.search.ChipMessage
import `in`.onpy.lightview.host.search.ChipStateMessage
import `in`.onpy.lightview.host.search.ClauseMessage
import `in`.onpy.lightview.host.search.CollectionFilterMessage
import `in`.onpy.lightview.host.search.DaysFilterMessage
import `in`.onpy.lightview.host.search.FilterMessage
import `in`.onpy.lightview.host.search.MediaTypeMessage
import `in`.onpy.lightview.host.search.ModeMessage
import `in`.onpy.lightview.host.search.MonthFilterMessage
import `in`.onpy.lightview.host.search.MonthMessage
import `in`.onpy.lightview.host.search.PersonFilterMessage
import `in`.onpy.lightview.host.search.PhotoCollectionMessage
import `in`.onpy.lightview.host.search.PickMessage
import `in`.onpy.lightview.host.search.PlaceCountMessage
import `in`.onpy.lightview.host.search.PlaceFilterMessage
import `in`.onpy.lightview.host.search.SearchAnswerMessage
import `in`.onpy.lightview.host.search.SearchApi
import `in`.onpy.lightview.host.search.SearchDayMessage
import `in`.onpy.lightview.host.search.SearchRequestMessage
import `in`.onpy.lightview.host.search.SeasonFilterMessage
import `in`.onpy.lightview.host.search.SeasonMessage
import `in`.onpy.lightview.host.search.SectionKindMessage
import `in`.onpy.lightview.host.search.SectionMessage
import `in`.onpy.lightview.host.search.SuggestionMessage
import `in`.onpy.lightview.host.search.TypeFilterMessage
import `in`.onpy.lightview.host.search.YearMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.Month

internal class SearchHost(private val scope: CoroutineScope, private val engine: EngineCalls) : SearchApi {
    /** The search still running, if any; touched only on the main thread, where Pigeon calls. */
    private var searching: Deferred<SearchAnswer>? = null

    override suspend fun search(request: SearchRequestMessage): SearchAnswerMessage {
        searching?.cancel()
        val call =
            scope.async {
                engine {
                    val started = System.nanoTime()
                    search.search(request.toEngine()).also { it.logCost(started) }
                }
            }
        searching = call
        // An engine that won't open, or a search that throws, leaves Search showing why, not waiting.
        val answer =
            try {
                call.await()
            } catch (e: CancellationException) {
                // Superseded: the app has dropped it already.
                throw e
            } catch (e: Exception) {
                Log.w("LightView", "search failed\n" + LogFile.failure(e))
                return SearchAnswerMessage(
                    chips = emptyList(),
                    items = emptyList(),
                    sections = emptyList(),
                    cantLoad = true,
                    indexingLeft = 0,
                    declined = emptyList(),
                )
            } finally {
                if (searching === call) searching = null
            }
        return SearchAnswerMessage(
            chips = answer.chips.map { it.toMessage() },
            items = answer.items,
            sections =
                answer.sections.map {
                    SectionMessage(
                        it.start.toLong(),
                        SectionKindMessage.entries[it.kind.ordinal],
                    )
                },
            cantLoad = answer.cantLoad,
            indexingLeft = ((answer.status as? PhotoStatus.Ready)?.indexingLeft ?: 0).toLong(),
            declined = answer.declined.toList(),
        )
    }

    override fun cancelSearch() {
        searching?.cancel()
    }

    override suspend fun suggest(text: String): List<SuggestionMessage> =
        engine {
            search.suggest(text).map {
                SuggestionMessage(
                    it.pick.value.toMessage(),
                    it.pick.label,
                    it.photos,
                    it.replaceFrom.toLong(),
                )
            }
        }

    override fun prepareSearch() {
        scope.launch { engine { this.prepareSearch() } }
    }

    override suspend fun places(): List<PlaceCountMessage> =
        engine { search.places().map { PlaceCountMessage(it.id, it.name, it.count) } }

    override suspend fun cameras(): List<CameraCountMessage> =
        engine { search.cameras().map { CameraCountMessage(it.name, it.count, it.maker, it.model) } }

    override suspend fun years(): List<YearMessage> =
        engine { search.years().map { YearMessage(it.year.toLong(), it.itemId) } }

    override suspend fun days(clauses: List<ClauseMessage>): List<SearchDayMessage> =
        engine {
            timeline.days(clauses.toQuery()).map { SearchDayMessage(it.day.toEpochDay(), it.count, it.signature) }
        }

    override suspend fun between(clauses: List<ClauseMessage>, fromDay: Long, untilDay: Long): List<String> =
        engine {
            timeline
                .between(LocalDate.ofEpochDay(fromDay), LocalDate.ofEpochDay(untilDay), clauses.toQuery())
                .map { it.id }
        }

    private fun List<ClauseMessage>.toQuery() = ItemQuery.Search(map { it.toEngine() })

    private fun SearchRequestMessage.toEngine() =
        SearchRequest(
            text,
            chosen.map { it.toEngine() },
            declined.toSet(),
            picks.mapValues { (_, values) -> values.map { it.toEngine() } },
        )

    // The messages' enums are declared in the engine's order: pigeon_clients_test checks it.
    private fun ClauseMessage.toEngine() = Clause(values.map { it.toEngine() }, Mode.entries[mode.ordinal])

    // The engine labels with "" what the app words itself.
    private fun Chip.toMessage() =
        ChipMessage(
            mode = ModeMessage.entries[clause.mode.ordinal],
            values =
                clause.values.zip(
                    labels,
                ) { value, label -> PickMessage(value.toMessage(), label.ifEmpty { null }) },
            start = start.toLong(),
            end = end.toLong(),
            key = key,
            state = ChipStateMessage.entries[state.ordinal],
            candidates = candidates.map { PickMessage(it.value.toMessage(), it.label.ifEmpty { null }) },
            steppedFrom = steppedFrom,
        )

    private fun FilterMessage.toEngine(): Filter =
        when (this) {
            is PersonFilterMessage -> Filter.Person(id)
            is PlaceFilterMessage -> Filter.Place(id)
            is DaysFilterMessage -> Filter.Days(LocalDate.ofEpochDay(fromDay), LocalDate.ofEpochDay(toDay))
            is SeasonFilterMessage -> Filter.Season(Season.entries[season.ordinal], year?.toInt())
            is MonthFilterMessage -> Filter.Month(Month.entries[month.ordinal], year?.toInt())
            is CameraFilterMessage -> Filter.Camera(name)
            is TypeFilterMessage -> Filter.Type(MediaType.entries[type.ordinal])
            is CollectionFilterMessage -> Filter.Collection(PhotoCollection.entries[collection.ordinal])
        }

    private fun Filter.toMessage(): FilterMessage =
        when (this) {
            is Filter.Person -> {
                PersonFilterMessage(id)
            }

            is Filter.Place -> {
                PlaceFilterMessage(id)
            }

            is Filter.Days -> {
                DaysFilterMessage(from.toEpochDay(), to.toEpochDay())
            }

            is Filter.Season -> {
                SeasonFilterMessage(SeasonMessage.entries[season.ordinal], year?.toLong())
            }

            is Filter.Month -> {
                MonthFilterMessage(MonthMessage.entries[month.ordinal], year?.toLong())
            }

            is Filter.Camera -> {
                CameraFilterMessage(name)
            }

            is Filter.Type -> {
                TypeFilterMessage(MediaTypeMessage.entries[type.ordinal])
            }

            is Filter.Collection -> {
                CollectionFilterMessage(PhotoCollectionMessage.entries[collection.ordinal])
            }
        }
}

// Logcat only, and counts only, so slow searches show without filling the log file.
private fun SearchAnswer.logCost(started: Long) {
    val scored = if (status is PhotoStatus.Ready) "scored" else "not asked or unavailable"
    val steps =
        listOf(
            "vocabulary" to cost.vocabulary,
            "reading" to cost.reading,
            "docs" to cost.docs,
            "scan" to cost.scan,
            "vector read" to cost.vectors,
            "text encode" to cost.encode,
            "scoring" to cost.scoring,
        )
    Log.i(
        "LightView",
        "search ${(System.nanoTime() - started) / 1_000_000} ms: ${cost.scanned} scanned, " +
            "${items.size} found, photo search $scored; " +
            steps.joinToString { (step, time) -> "$step ${time.inWholeMilliseconds} ms" },
    )
}
