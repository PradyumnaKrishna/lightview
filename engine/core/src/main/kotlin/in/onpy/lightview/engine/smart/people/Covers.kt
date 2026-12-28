// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.people

import `in`.onpy.lightview.engine.smart.analysis.FaceLook
import `in`.onpy.lightview.engine.smart.analysis.ramp
import `in`.onpy.lightview.engine.smart.people.People.State
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** Choose cover's suggestions. */
private const val SUGGESTED = 12

/** Looked at closer: on public photos the best of these is the best of all a person has. */
private const val PERSON_LOOKS = 24
private const val GROUP_LOOKS = 12

/** Groups nobody named that are looked at, the largest. */
private const val GROUPS = 40

/** By how much a face must beat the cover shown to take its place: covers don't move for nothing. */
private const val STEADY = 0.05

/** At or over this cosine two faces are one shot, however far apart they were taken. */
private const val SAME = 0.90f

/** Within [BURST_MS] of each other, two faces at or over this cosine are one shot: a burst, or copies of one moment. */
private const val BURST = 0.75f
private const val BURST_MS = 60_000L

/**
 * Which faces stand for the people of [state]. Public photos of people judged by eye chose the weights: sharp eyes, a
 * face turned to the camera, good light and a smile, each beside the person's own other faces, as a fixed bar would call
 * darker skin badly lit. A face with a flaw comes after every one without.
 *
 * Only [looks] can tell most of it, so until a person's candidates are looked at, but for the few whose photo can't be
 * read, [FaceQuality.cover] stands in and their cover stays the one it chose.
 */
internal class Covers(private val state: State, private val looks: Map<Long, FaceLook?>) {
    private class Rated(val face: People.Face, val score: Double, val flawed: Boolean)

    private val everyone = state.mirror.persons.mapNotNull { Who.of(it.id) }

    /** The faces still to look at, those of the people shown first ahead. */
    fun unseen(): List<People.Face> {
        val (named, groups) = everyone.filter { it.id !in state.hidden }.partition { it is Who.Person }
        val largest = groups.sortedWith(compareBy({ -state.facesOf(it).size }, { it.id })).take(GROUPS)
        return (named + largest).flatMap { candidates(it) }.filter { it.id !in looks }
    }

    /** Each person's cover: [before]'s, unless it left them or another is better by [STEADY]. */
    fun best(before: Set<String>): Set<String> =
        everyone.mapNotNullTo(HashSet()) { who ->
            val rated = rated(who).ifEmpty { return@mapNotNullTo null }
            val best = rated.first()
            val kept = rated.firstOrNull { it.face.key.toString() in before }
            val stays = kept != null && kept.flawed == best.flawed && kept.score + STEADY > best.score
            (if (stays) kept else best)?.face?.key?.toString()
        }

    /** The faces to suggest among those of [who] that [visible] keeps: one a shot, spread over the years, best first. */
    fun suggested(who: Who, visible: (People.Face) -> Boolean): List<People.Face> {
        val left = rated(who).filterTo(mutableListOf()) { visible(it.face) }
        val kept = mutableListOf<People.Face>()
        val years = HashMap<Int, Int>()
        while (left.isNotEmpty() && kept.size < SUGGESTED) {
            // A year shown already counts less; the first is the plain best.
            val next =
                left.minWith(
                    compareBy<Rated> { it.flawed }
                        .thenByDescending { it.score - AGAIN * (years[it.face.year] ?: 0) }
                        .thenBy { it.face.id },
                )
            left -= next
            if (kept.any { sameShot(it, next.face) }) continue
            years.merge(next.face.year, 1, Int::plus)
            kept += next.face
        }
        return kept
    }

    /** The clearest, a face unlike the person's others last. */
    private fun candidates(who: Who): List<People.Face> {
        val odd = odd(who)
        return state
            .facesOf(who)
            .map { it.face }
            .filter { state.vectors.has(it.id) }
            .sortedWith(compareBy({ it.id in odd }, { -it.cover }, { it.id }))
            .take(if (who is Who.Person) PERSON_LOOKS else GROUP_LOOKS)
    }

    private fun rated(who: Who): List<Rated> {
        val all = candidates(who)
        val candidates = all.filter { it.id in looks }
        val rated =
            if (candidates.isNotEmpty() && candidates.size * 4 >= all.size * 3) {
                val odd = odd(who)
                val usual = Usual(candidates.mapNotNull { looks[it.id] })
                val likeness = likeness(who)
                val last = candidates.maxOf { it.year }
                candidates.map { face ->
                    val look = looks[face.id] ?: return@map Rated(face, 0.0, flawed = true)
                    val recent = RECENT * ramp(face.year.toFloat(), last - 10f, last.toFloat())
                    Rated(
                        face,
                        usual.score(face, look, likeness.getValue(face.id)) + recent,
                        face.id in odd || usual.flawed(face, look),
                    )
                }
            } else {
                state.facesOf(who).map { Rated(it.face, it.face.cover, flawed = false) }
            }
        return rated.sortedWith(compareBy({ it.flawed }, { -it.score }, { it.face.key.toString() }))
    }

    private val likenesses = HashMap<Who, Map<Long, Float>>()

    /** Each face's cosine to the mean of the person's faces. */
    private fun likeness(who: Who): Map<Long, Float> =
        likenesses.getOrPut(who) {
            val vectors = state.vectors
            val at =
                state.facesOf(who).filter { vectors.has(it.face.id) }.associate {
                    it.face.id to
                        vectors.indexOf(it.face.id)
                }
            val mean = FloatArray(vectors.dimension).also { sum -> at.values.forEach { vectors.addTo(sum, it) } }
            val length = sqrt(mean.sumOf { (it * it).toDouble() }).toFloat().coerceAtLeast(1e-6f)
            at.mapValues { vectors.dot(it.value, mean) / length }
        }

    /** Probably someone else: far from the mean, and further than the person's others mostly are. */
    private fun odd(who: Who): Set<Long> {
        val likeness = likeness(who)
        if (likeness.isEmpty()) return emptySet()
        val usual = likeness.values.toList().median()
        return likeness.filterValues { it < 0.5f && it < usual - 0.15f }.keys
    }

    private fun sameShot(a: People.Face, b: People.Face): Boolean {
        val vectors = state.vectors
        if (!vectors.has(a.id) || !vectors.has(b.id)) return false
        val alike = vectors.cosine(vectors.indexOf(a.id), vectors.indexOf(b.id))
        val near = a.taken != 0L && b.taken != 0L && abs(a.taken - b.taken) <= BURST_MS
        return alike >= SAME || (near && alike >= BURST)
    }

    /** The middle of a person's faces. The fewer they are, the more the pose and mouth lean on most people's. */
    private class Usual(looks: List<FaceLook>) {
        private val light = looks.map { it.light }.ifEmpty { listOf(1f) }.median()
        private val mouth = blend(looks.map { it.mouth }, 0.83f, 5)
        private val nod = blend(looks.map(::bare), 0.03f, 20)

        /** A smile lifts the mouth's corners, which reads as looking down: taken out by how much wider the mouth is. */
        private fun bare(look: FaceLook) = look.nod - (look.mouth - mouth)

        private fun down(look: FaceLook) = bare(look) - nod

        fun score(face: People.Face, look: FaceLook, likeness: Float): Double {
            val quality = face.quality
            val bright = look.light / light
            val facing =
                1 - 0.9 * ramp(abs(quality.yaw), 0.2f, 0.75f) - 0.8 * ramp(down(look), 0.02f, 0.13f) -
                    0.5 * ramp(abs(look.roll), 15f, 45f)
            val lit =
                ramp(bright, 0.5f, 0.85f) * (1 - ramp(bright, 1.35f, 1.75f)) *
                    (1 - 0.6 * ramp(look.sides, 0.3f, 0.9f)) * (1 - ramp(look.blown, 0.03f, 0.2f))
            return mean(
                0.15 to ramp(quality.norm ?: 0f, 25f, 36f),
                0.20 to ramp(ln(look.eyes.coerceAtLeast(1f)), ln(3f), ln(250f)),
                0.05 to 1 - ramp(look.grain, 2.5f, 7f),
                0.10 to ramp(ln(quality.size.coerceAtLeast(1).toFloat()), ln(40f), ln(220f)),
                0.20 to facing.coerceAtLeast(0.0),
                0.12 to lit,
                0.10 to ramp(likeness, 0.45f, 0.7f),
                0.15 to 0.4 + 0.6 * ramp(look.mouth - mouth, 0f, 0.18f),
                0.05 to 1 - ramp(look.off, 0.02f, 0.2f),
                0.05 to 1 - ramp(look.beside, 0.03f, 0.25f),
            )
        }

        fun flawed(face: People.Face, look: FaceLook): Boolean =
            look.off > 0.12f || look.beside > 0.18f || look.light / light !in 0.55f..1.7f || look.blown > 0.15f ||
                abs(face.quality.yaw) > 0.65f || down(look) > 0.16f || face.quality.size < 48

        private fun blend(own: List<Float>, most: Float, weight: Int): Float =
            if (own.isEmpty()) most else (own.size * own.median() + weight * most) / (own.size + weight)
    }

    private companion object {
        const val AGAIN = 0.05
        const val RECENT = 0.02

        /** Geometric, so one poor signal pulls a face well down without having the last word. */
        fun mean(vararg parts: Pair<Double, Double>): Double =
            exp(parts.sumOf { (weight, value) -> weight * ln(value + 1e-3) } / parts.sumOf { it.first })
    }
}

private val People.Face.year: Int
    get() = if (taken == 0L) 0 else Instant.ofEpochMilli(taken).atZone(ZoneOffset.UTC).year

private fun List<Float>.median(): Float = sorted().let { (it[(size - 1) / 2] + it[size / 2]) / 2 }
