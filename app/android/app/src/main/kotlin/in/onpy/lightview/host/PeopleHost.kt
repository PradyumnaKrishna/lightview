// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.library.ItemFace
import `in`.onpy.lightview.engine.ml.People
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.FaceKey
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

/**
 * People over contract v4: everyone People shows, pushed as it changes,
 * the faces of a photo and of a person, and the user's changes. Face keys from the app are
 * checked here once; one that isn't a key changes nothing.
 */
internal class PeopleHost(scope: CoroutineScope, private val engine: () -> LightViewEngine) :
    PeopleStreamHandler(),
    PeopleApi {
    private val streaming = Streaming(scope)

    private val undos = LinkedHashMap<Long, People.Undo>()
    private var nextUndo = 0L

    override fun onListen(p0: Any?, sink: PigeonEventSink<PeopleMessage>) =
        streaming.start({
            val library = engine().library
            library.peopleShown().map { shown ->
                PeopleMessage(shown.people.map { it.toMessage() }, shown.moves, shown.changes)
            }
        }, sink::success) { sink.error("engine", it.message, null) }

    override fun onCancel(p0: Any?) = streaming.stop()

    override suspend fun suggestions(personId: String): List<SuggestionMessage> =
        io {
            val suggestions = people().suggestions(personId)
            val shown = shownFaces(suggestions.flatMap { it.faces })
            suggestions.mapNotNull { it.toMessage(shown) }
        }

    override suspend fun questions(): List<QuestionMessage> =
        io {
            val questions = people().questions()
            val shown = shownFaces(questions.flatMap { it.suggestion.faces })
            questions.mapNotNull { q -> q.suggestion.toMessage(shown)?.let { QuestionMessage(q.person, it) } }
        }

    override suspend fun questionCount(): Long = io { people().questionCount().toLong() }

    override suspend fun answer(id: String, yes: List<String>, no: List<String>): PersonOutcomeMessage =
        undoable(io { people().answer(id, yes.mapNotNull(FaceKey::parse), no.mapNotNull(FaceKey::parse)) })

    override suspend fun candidates(faceKey: String): List<String> =
        FaceKey.parse(faceKey)?.let { face -> io { people().candidates(face) } }.orEmpty()

    /** One lookup of [faces]; the function gives a subset's shown faces in order, null when none is. */
    private suspend fun shownFaces(faces: List<FaceKey>): (List<FaceKey>) -> List<FaceMessage>? {
        val found = engine().library.facesWithKeys(faces.map { it.toString() }).associateBy { it.key }
        return { some -> some.mapNotNull { found[it.toString()]?.toMessage() }.ifEmpty { null } }
    }

    override suspend fun personFaces(personId: String): List<FaceMessage> =
        io {
            val shown = engine().library.personFaces(personId).associateBy { it.key }
            people().coverFaces(personId, shown.keys.toList()).map { shown.getValue(it).toMessage() }
        }

    override suspend fun facesIn(itemId: String): List<FaceInItemMessage> =
        io {
            engine().library.facesIn(itemId).map {
                FaceInItemMessage(it.face.toMessage(), it.personId, it.name, it.personHidden, it.atBack)
            }
        }

    override suspend fun faceImage(faceKey: String): String? =
        FaceKey.parse(faceKey)?.let { io { engine().smartFeatures.faceImage(it)?.path } }

    override suspend fun rename(id: String, name: String): PersonOutcomeMessage =
        named(name) { undoable(io { people().rename(id, it) }) }

    override suspend fun setHidden(id: String, hidden: Boolean): PersonOutcomeMessage =
        io { people().setHidden(id, hidden).toMessage() }

    override suspend fun setCover(id: String, faceKey: String): PersonOutcomeMessage {
        val face = FaceKey.parse(faceKey) ?: return outcome(PersonResult.NOT_FOUND)
        return io { people().setCover(id, face).toMessage() }
    }

    override suspend fun decide(id: String, faceKeys: List<String>, confirmed: Boolean): PersonOutcomeMessage =
        io { people().decide(id, faceKeys.mapNotNull(FaceKey::parse), confirmed).toMessage() }

    override suspend fun removeItems(id: String, itemIds: List<String>): PersonOutcomeMessage =
        io { people().removeItems(id, itemIds).toMessage() }

    override suspend fun newPerson(faceKeys: List<String>, name: String): PersonOutcomeMessage =
        named(name) { parsed ->
            val faces = faceKeys.mapNotNull(FaceKey::parse)
            if (faces.isEmpty()) {
                outcome(PersonResult.NOT_FOUND)
            } else {
                io { outcome(PersonResult.DONE, people().newPerson(faces, parsed)) }
            }
        }

    override suspend fun ignoreFace(faceKey: String, ignored: Boolean) {
        FaceKey.parse(faceKey)?.let { io { people().ignore(it, ignored) } }
    }

    override suspend fun merge(into: String, others: List<String>): PersonOutcomeMessage =
        undoable(io { people().merge(into, others) })

    override suspend fun undo(undo: Long) {
        val taken = synchronized(undos) { undos.remove(undo) } ?: return
        io { people().undo(taken) }
    }

    /** [done] as a message, its undo kept under a handle the app passes back to [undo]. */
    private fun undoable(done: People.Undoable): PersonOutcomeMessage =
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

    /** [result], with the people stream's count that shows it: People's changes are written by now. */
    private fun outcome(result: PersonResult, id: String? = null, undo: Long? = null) =
        PersonOutcomeMessage(result, id, people().moves.changes.value, undo)

    private fun People.Outcome.toMessage() =
        when (this) {
            is People.Outcome.Done -> outcome(PersonResult.DONE, id)
            People.Outcome.NotFound -> outcome(PersonResult.NOT_FOUND)
        }

    /** [then] with [name] as a person's name, null when blank; a name that can't be one is refused. */
    private inline fun named(name: String, then: (AlbumName?) -> PersonOutcomeMessage): PersonOutcomeMessage {
        if (name.isBlank()) return then(null)
        return then(AlbumName.parse(name) ?: return outcome(PersonResult.BAD_NAME))
    }

    private fun people() = engine().smartFeatures.people

    private companion object {
        const val KEPT_UNDOS = 16
    }
}

// Translations only: Pigeon files can't share the engine's types.
private fun People.Suggestion.toMessage(shown: (List<FaceKey>) -> List<FaceMessage>?) =
    shown(faces)?.let { SuggestionMessage(group, it, score.toDouble(), person) }

private fun ItemFace.toMessage() = FaceMessage(itemId, key, x0, y0, x1, y1)

private fun `in`.onpy.lightview.engine.library.PersonSummary.toMessage() =
    PersonMessage(id, name, hidden, cover.toMessage(), photos.toLong())
