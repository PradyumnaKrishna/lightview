// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.library.ItemFace
import `in`.onpy.lightview.engine.ml.People
import `in`.onpy.lightview.engine.user.AlbumName
import `in`.onpy.lightview.engine.user.FaceKey
import `in`.onpy.lightview.engine.user.PersonChoices
import `in`.onpy.lightview.host.people.FaceInItemMessage
import `in`.onpy.lightview.host.people.FaceMessage
import `in`.onpy.lightview.host.people.PartMessage
import `in`.onpy.lightview.host.people.PeopleApi
import `in`.onpy.lightview.host.people.PeopleMessage
import `in`.onpy.lightview.host.people.PeopleStreamHandler
import `in`.onpy.lightview.host.people.PersonMessage
import `in`.onpy.lightview.host.people.PersonOutcomeMessage
import `in`.onpy.lightview.host.people.PersonResult
import `in`.onpy.lightview.host.people.PigeonEventSink
import `in`.onpy.lightview.host.people.SuggestionMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map

/**
 * People over contract v3: everyone People shows, pushed as it changes,
 * the faces of a photo and of a person, and the user's changes. Face keys from the app are
 * checked here once; one that isn't a key changes nothing.
 */
internal class PeopleHost(scope: CoroutineScope, private val engine: () -> LightViewEngine) :
    PeopleStreamHandler(),
    PeopleApi {
    private val streaming = Streaming(scope)

    /** Merges and answers the app may still take back; the newest few. */
    private val undos = LinkedHashMap<Long, PersonChoices.Undo>()
    private var nextUndo = 0L

    override fun onListen(p0: Any?, sink: PigeonEventSink<PeopleMessage>) =
        streaming.start({
            val library = engine().library
            library.changes().map { PeopleMessage(library.people().map { it.toMessage() }) }
        }, sink::success) { sink.error("engine", it.message, null) }

    override fun onCancel(p0: Any?) = streaming.stop()

    override suspend fun suggestions(personId: String): List<SuggestionMessage> =
        io {
            engine().people.suggestions(personId).mapNotNull { s ->
                val faces = engine().library.facesWithKeys(s.faces.map { it.toString() })
                faces.takeIf { it.isNotEmpty() }?.let {
                    SuggestionMessage(
                        s.group,
                        it.map { f ->
                            f.toMessage()
                        },
                        s.score.toDouble(),
                        s.person,
                    )
                }
            }
        }

    override suspend fun answer(id: String, yes: List<String>, no: List<String>): PersonOutcomeMessage =
        undoable(io { engine().people.answer(id, yes.mapNotNull(FaceKey::parse), no.mapNotNull(FaceKey::parse)) })

    override suspend fun candidates(faceKey: String): List<String> =
        FaceKey.parse(faceKey)?.let { face -> io { engine().people.candidates(face) } }.orEmpty()

    override suspend fun parts(personId: String): List<PartMessage> =
        io {
            engine().people.parts(personId).mapNotNull { part ->
                engine()
                    .library
                    .facesWithKeys(part.faces.map { it.toString() })
                    .takeIf { it.isNotEmpty() }
                    ?.let { faces -> PartMessage(faces.map { it.toMessage() }, part.merged) }
            }
        }

    override suspend fun personFaces(personId: String): List<FaceMessage> =
        io { engine().library.personFaces(personId).map { it.toMessage() } }

    override suspend fun facesIn(itemId: String): List<FaceInItemMessage> =
        io {
            engine().library.facesIn(itemId).map {
                FaceInItemMessage(it.face.toMessage(), it.personId, it.name, it.personHidden)
            }
        }

    override suspend fun faceImage(faceKey: String): String? =
        FaceKey.parse(faceKey)?.let { engine().faceImage(it)?.path }

    override suspend fun rename(id: String, name: String): PersonOutcomeMessage {
        val parsed = if (name.isBlank()) null else AlbumName.parse(name) ?: return outcome(PersonResult.BAD_NAME)
        return io { engine().people.rename(id, parsed).toMessage() }
    }

    override suspend fun setHidden(id: String, hidden: Boolean): PersonOutcomeMessage =
        io { engine().people.setHidden(id, hidden).toMessage() }

    override suspend fun setCover(id: String, faceKey: String): PersonOutcomeMessage {
        val face = FaceKey.parse(faceKey) ?: return outcome(PersonResult.NOT_FOUND)
        return io { engine().people.setCover(id, face).toMessage() }
    }

    override suspend fun decide(id: String, faceKeys: List<String>, confirmed: Boolean): PersonOutcomeMessage =
        io { engine().people.decide(id, faceKeys.mapNotNull(FaceKey::parse), confirmed).toMessage() }

    override suspend fun removeItems(id: String, itemIds: List<String>): PersonOutcomeMessage =
        io { engine().people.removeItems(id, itemIds).toMessage() }

    override suspend fun newPerson(faceKeys: List<String>, name: String): PersonOutcomeMessage {
        val parsed = if (name.isBlank()) null else AlbumName.parse(name) ?: return outcome(PersonResult.BAD_NAME)
        val faces = faceKeys.mapNotNull(FaceKey::parse)
        if (faces.isEmpty()) return outcome(PersonResult.NOT_FOUND)
        return io { PersonOutcomeMessage(PersonResult.DONE, engine().people.newPerson(faces, parsed)) }
    }

    override suspend fun ignoreFace(faceKey: String, ignored: Boolean) {
        FaceKey.parse(faceKey)?.let { io { engine().people.ignore(it, ignored) } }
    }

    override suspend fun merge(into: String, others: List<String>, name: String): PersonOutcomeMessage {
        val parsed = if (name.isBlank()) null else AlbumName.parse(name) ?: return outcome(PersonResult.BAD_NAME)
        return undoable(io { engine().people.merge(into, others, parsed) })
    }

    override suspend fun undo(undo: Long) {
        val taken = synchronized(undos) { undos.remove(undo) } ?: return
        io { engine().people.undo(taken) }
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
                        // Only the newest are offered back: a toast, or Review's History.
                        while (undos.size > KEPT_UNDOS) undos.remove(undos.keys.first())
                        handle
                    }
                PersonOutcomeMessage(PersonResult.DONE, done.id, handle)
            }
        }

    private fun outcome(result: PersonResult) = PersonOutcomeMessage(result)

    private companion object {
        const val KEPT_UNDOS = 64
    }
}

// Translations only: Pigeon files can't share the engine's types.
private fun ItemFace.toMessage() = FaceMessage(itemId, key, x0, y0, x1, y1)

private fun `in`.onpy.lightview.engine.library.PersonSummary.toMessage() =
    PersonMessage(id, name, hidden, cover.toMessage(), photos.toLong())

private fun People.Outcome.toMessage() =
    when (this) {
        is People.Outcome.Done -> PersonOutcomeMessage(PersonResult.DONE, id)
        People.Outcome.NotFound -> PersonOutcomeMessage(PersonResult.NOT_FOUND)
    }
