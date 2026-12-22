// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.data.identity.DisplayName
import `in`.onpy.lightview.engine.data.identity.FaceKey
import `in`.onpy.lightview.engine.smart.people.ItemFace
import `in`.onpy.lightview.engine.smart.people.People
import `in`.onpy.lightview.host.people.FaceInItemMessage
import `in`.onpy.lightview.host.people.FaceMessage
import `in`.onpy.lightview.host.people.PeopleApi
import `in`.onpy.lightview.host.people.PeopleMessage
import `in`.onpy.lightview.host.people.PeopleStreamHandler
import `in`.onpy.lightview.host.people.PersonMessage
import `in`.onpy.lightview.host.people.PersonOutcomeMessage
import `in`.onpy.lightview.host.people.PersonResult
import `in`.onpy.lightview.host.people.PigeonEventSink
import `in`.onpy.lightview.host.people.QuestionMessage
import `in`.onpy.lightview.host.people.SuggestionMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map

/** Face keys from the app are checked here once; one that isn't a key changes nothing. */
internal class PeopleHost(scope: CoroutineScope, private val engine: EngineCalls) :
    PeopleStreamHandler(),
    PeopleApi {
    private val streaming = Streaming(scope)

    private val undos = LinkedHashMap<Long, People.Undo>()
    private var nextUndo = 0L

    override fun onListen(p0: Any?, sink: PigeonEventSink<PeopleMessage>) =
        streaming.start({
            engine {
                smartFeatures.people.shown().map { shown ->
                    PeopleMessage(
                        shown.people.map { it.toMessage() },
                        shown.moves,
                        shown.changes,
                        shown.questionCount.toLong(),
                    )
                }
            }
        }, sink::success, sink::error)

    override fun onCancel(p0: Any?) = streaming.stop()

    override suspend fun suggestions(personId: String): List<SuggestionMessage> =
        engine {
            val suggestions = smartFeatures.people.suggestions(personId)
            val shown = shownFaces(suggestions.flatMap { it.faces })
            suggestions.mapNotNull { it.toMessage(shown) }
        }

    override suspend fun questions(): List<QuestionMessage> =
        engine {
            val questions = smartFeatures.people.questions()
            val shown = shownFaces(questions.flatMap { it.suggestion.faces })
            questions.mapNotNull { q -> q.suggestion.toMessage(shown)?.let { QuestionMessage(q.person, it) } }
        }

    override suspend fun answer(id: String, yes: List<String>, no: List<String>): PersonOutcomeMessage =
        undoable(people { commands.answer(id, yes.mapNotNull(FaceKey::parse), no.mapNotNull(FaceKey::parse)) })

    override suspend fun candidates(faceKey: String): List<String> =
        FaceKey.parse(faceKey)?.let { face -> people { candidates(face) } }.orEmpty()

    override suspend fun personFaces(personId: String): List<FaceMessage> =
        engine {
            val shown = peopleFaces.ofPerson(personId).associateBy { it.key }
            smartFeatures.people.coverFaces(personId, shown.keys.toList()).map { shown.getValue(it).toMessage() }
        }

    override suspend fun facesIn(itemId: String): List<FaceInItemMessage> =
        engine {
            peopleFaces.inItem(itemId).map {
                FaceInItemMessage(it.face.toMessage(), it.personId, it.name, it.atBack)
            }
        }

    override suspend fun faceImage(faceKey: String): String? =
        FaceKey.parse(faceKey)?.let { engine { smartFeatures.people.faceImage(it)?.path } }

    override suspend fun rename(id: String, name: String): PersonOutcomeMessage =
        named(name) { undoable(people { commands.rename(id, it) }) }

    override suspend fun setHidden(id: String, hidden: Boolean): PersonOutcomeMessage =
        people { commands.setHidden(id, hidden) }.toMessage()

    override suspend fun setCover(id: String, faceKey: String): PersonOutcomeMessage {
        val face = FaceKey.parse(faceKey) ?: return outcome(PersonResult.NOT_FOUND)
        return people { commands.setCover(id, face) }.toMessage()
    }

    override suspend fun decide(id: String, faceKeys: List<String>, confirmed: Boolean): PersonOutcomeMessage =
        people { commands.decide(id, faceKeys.mapNotNull(FaceKey::parse), confirmed) }.toMessage()

    override suspend fun removeItems(id: String, itemIds: List<String>): PersonOutcomeMessage =
        people { commands.removeItems(id, itemIds) }.toMessage()

    override suspend fun newPerson(faceKeys: List<String>, name: String): PersonOutcomeMessage =
        named(name) { parsed ->
            val faces = faceKeys.mapNotNull(FaceKey::parse)
            if (faces.isEmpty()) {
                outcome(PersonResult.NOT_FOUND)
            } else {
                outcome(PersonResult.DONE, people { commands.newPerson(faces, parsed) })
            }
        }

    override suspend fun ignoreFace(faceKey: String, ignored: Boolean) {
        FaceKey.parse(faceKey)?.let { people { commands.ignore(it, ignored) } }
    }

    override suspend fun merge(into: String, others: List<String>): PersonOutcomeMessage =
        undoable(people { commands.merge(into, others) })

    override suspend fun undo(undo: Long) {
        val taken = synchronized(undos) { undos.remove(undo) } ?: return
        people { commands.undo(taken) }
    }

    private suspend fun undoable(done: People.Undoable): PersonOutcomeMessage =
        when (done) {
            People.Undoable.NotFound -> {
                outcome(PersonResult.NOT_FOUND)
            }

            is People.Undoable.Done -> {
                val handle =
                    synchronized(undos) {
                        val handle = nextUndo++
                        undos[handle] = done.undo
                        // Only the newest are offered back: an Undo toast lasts 3 s.
                        while (undos.size > KEPT_UNDOS) undos.remove(undos.keys.first())
                        handle
                    }
                outcome(PersonResult.DONE, done.id, handle)
            }
        }

    /** People's changes are written by now, so the stream's count already shows this one. */
    private suspend fun outcome(result: PersonResult, id: String? = null, undo: Long? = null) =
        PersonOutcomeMessage(result, id, people { moves.changes.value }, undo)

    private suspend fun People.Outcome.toMessage() =
        when (this) {
            is People.Outcome.Done -> outcome(PersonResult.DONE, id)
            People.Outcome.NotFound -> outcome(PersonResult.NOT_FOUND)
        }

    private suspend inline fun named(name: String, then: (DisplayName?) -> PersonOutcomeMessage): PersonOutcomeMessage {
        if (name.isBlank()) return then(null)
        return then(DisplayName.parse(name) ?: return outcome(PersonResult.BAD_NAME))
    }

    private suspend fun <T> people(call: suspend People.() -> T): T = engine { smartFeatures.people.call() }

    private companion object {
        const val KEPT_UNDOS = 16
    }
}

// Translations only: Pigeon files can't share the engine's types.
private fun People.Suggestion.toMessage(shown: (List<FaceKey>) -> List<FaceMessage>?) =
    shown(faces)?.let { SuggestionMessage(group, it, person) }

private fun ItemFace.toMessage() = FaceMessage(itemId, key, x0, y0, x1, y1)

private suspend fun LightViewEngine.shownFaces(faces: List<FaceKey>): (List<FaceKey>) -> List<FaceMessage>? {
    val found = peopleFaces.withKeys(faces.map { it.toString() }).associateBy { it.key }
    return { some -> some.mapNotNull { found[it.toString()]?.toMessage() }.ifEmpty { null } }
}

private fun `in`.onpy.lightview.engine.smart.people.PersonSummary.toMessage() =
    PersonMessage(id, name, shortName, hidden, cover.toMessage(), photos.toLong())
