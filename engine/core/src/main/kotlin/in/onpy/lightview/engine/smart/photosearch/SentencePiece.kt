// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.photosearch

import `in`.onpy.lightview.engine.models.Inferred
import java.io.File
import java.io.IOException

/**
 * A SentencePiece BPE model (Gemma's `tokenizer.model`) run as Hugging Face's tokenizer runs it, the
 * reference SigLIP 2 was measured with:
 * - added pieces (control, unknown and user-defined) are matched first in the text as given, leftmost
 *   and longest;
 * - in the rest, spaces become `▁`, each character not in the vocabulary becomes its UTF-8 bytes, and
 *   pairs merge in Hugging Face's merge order ([earlier]);
 * - no BOS; EOS ends the IDs, which are cut to leave it room and padded to the length asked for.
 *
 * It doesn't lowercase: SigLIP 2's callers do.
 */
class SentencePiece private constructor(
    private val pieces: Array<String>,
    private val scores: FloatArray,
    private val bytes: IntArray,
    private val added: Map<Char, List<Int>>,
    private val eos: Int,
    private val pad: Int,
) {
    private val vocab = HashMap<String, Int>(pieces.size * 2).apply { pieces.forEachIndexed { id, p -> put(p, id) } }

    fun ids(text: String, length: Int): IntArray {
        require(length > 0) { "No room for EOS" }
        val ids = ArrayList<Int>()
        var plain = 0
        var at = 0
        while (at < text.length) {
            val match = added[text[at]]?.firstOrNull { text.startsWith(pieces[it], at) }
            if (match == null) {
                at++
                continue
            }
            if (plain < at) ids += merged(text.substring(plain, at))
            ids += match
            at += pieces[match].length
            plain = at
        }
        if (plain < text.length) ids += merged(text.substring(plain))
        val out = IntArray(length) { pad }
        val kept = minOf(ids.size, length - 1)
        for (i in 0 until kept) out[i] = ids[i]
        out[kept] = eos
        return out
    }

    private fun merged(text: String): List<Int> {
        val symbols = ArrayList<Int>()
        text.replace(' ', SPACE).codePoints().forEach { c ->
            // The reference refuses a lone surrogate; it becomes U+FFFD, as UTF-8 decoders make it, not Java's "?".
            val cp = if (c in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code) REPLACEMENT else c
            val char = String(Character.toChars(cp))
            val id = vocab[char]
            if (id != null) {
                symbols += id
            } else {
                char.toByteArray().forEach { symbols += bytes[it.toInt() and 0xFF] }
            }
        }
        while (true) {
            var best = -1
            var bestMerged = -1
            for (i in 0 until symbols.size - 1) {
                val merged = vocab[pieces[symbols[i]] + pieces[symbols[i + 1]]] ?: continue
                if (best < 0 ||
                    earlier(merged, symbols[i], symbols[i + 1], bestMerged, symbols[best], symbols[best + 1])
                ) {
                    best = i
                    bestMerged = merged
                }
            }
            if (best < 0) return symbols
            symbols[best] = bestMerged
            symbols.removeAt(best + 1)
        }
    }

    /**
     * Hugging Face's merge order, checked against all 580,604 merges in SigLIP 2's `tokenizer.json`:
     * the merged piece's score, highest first (-0 equal to 0), then the longer left piece, the longer
     * right one, and the lower IDs. Ties at one pair go to the leftmost.
     */
    private fun earlier(
        merged: Int,
        left: Int,
        right: Int,
        otherMerged: Int,
        otherLeft: Int,
        otherRight: Int,
    ): Boolean {
        val score = scores[merged] + 0f
        val otherScore = scores[otherMerged] + 0f
        if (score != otherScore) return score > otherScore
        val leftLength = length(left)
        val otherLeftLength = length(otherLeft)
        if (leftLength != otherLeftLength) return leftLength > otherLeftLength
        val rightLength = length(right)
        val otherRightLength = length(otherRight)
        if (rightLength != otherRightLength) return rightLength > otherRightLength
        if (merged != otherMerged) return merged < otherMerged
        if (left != otherLeft) return left < otherLeft
        return right < otherRight
    }

    private fun length(id: Int) = pieces[id].let { it.codePointCount(0, it.length) }

    companion object {
        private const val SPACE = '▁'
        private const val REPLACEMENT = 0xFFFD

        private const val NORMAL = 1
        private const val UNKNOWN = 2
        private const val CONTROL = 3
        private const val USER_DEFINED = 4
        private const val BYTE = 6

        private val BYTE_PIECE = Regex("<0x([0-9A-F]{2})>")

        /** The file is pinned by hash, so one this code can't run as the reference does is the model's fault. */
        fun read(file: File): Inferred<SentencePiece> =
            try {
                parse(file.readBytes())
            } catch (e: IOException) {
                Inferred.ModelBroken("tokenizer: can't read it: $e")
            } catch (e: IndexOutOfBoundsException) {
                Inferred.ModelBroken("tokenizer: not a SentencePiece model")
            } catch (e: IllegalStateException) {
                Inferred.ModelBroken("tokenizer: not a SentencePiece model: ${e.message}")
            } catch (e: IllegalArgumentException) {
                Inferred.ModelBroken("tokenizer: not a SentencePiece model: ${e.message}")
            }

        private fun parse(bytes: ByteArray): Inferred<SentencePiece> {
            val pieces = ArrayList<String>()
            val scores = ArrayList<Float>()
            val types = ArrayList<Int>()
            var eos = 2
            var pad = -1
            val model = Proto(bytes, 0, bytes.size)
            while (model.more()) {
                when (model.field()) {
                    1 -> {
                        val piece = model.message()
                        var text = ""
                        var score = 0f
                        var type = NORMAL
                        while (piece.more()) {
                            when (piece.field()) {
                                1 -> text = piece.string()
                                2 -> score = piece.float()
                                3 -> type = piece.varint().toInt()
                                else -> piece.skip()
                            }
                        }
                        pieces += text
                        scores += score
                        types += type
                    }

                    2 -> {
                        val trainer = model.message()
                        while (trainer.more()) {
                            when (trainer.field()) {
                                42 -> eos = trainer.varint().toInt()
                                43 -> pad = trainer.varint().toInt()
                                else -> trainer.skip()
                            }
                        }
                    }

                    else -> {
                        model.skip()
                    }
                }
            }
            val byteIds = IntArray(256) { -1 }
            pieces.indices.filter { types[it] == BYTE }.forEach { id ->
                BYTE_PIECE.matchEntire(pieces[id])?.let { byteIds[it.groupValues[1].toInt(16)] = id }
            }
            if (byteIds.any { it < 0 }) return Inferred.ModelBroken("tokenizer: a byte piece is missing")
            // Hugging Face's tokenizer.json, the reference, names the tab byte piece "\t", so there a tab
            // is an ordinary piece that merges into the tab runs.
            pieces[byteIds['\t'.code]] = "\t"
            val added =
                pieces.indices
                    .filter { types[it] == CONTROL || types[it] == UNKNOWN || types[it] == USER_DEFINED }
                    .filter { pieces[it].isNotEmpty() }
                    .sortedByDescending { pieces[it].length }
                    .groupBy { pieces[it][0] }
            return Inferred.Done(
                SentencePiece(pieces.toTypedArray(), scores.toFloatArray(), byteIds, added, eos, pad),
            )
        }
    }

    /** Just enough of protobuf's wire format for `sentencepiece_model.proto`. */
    private class Proto(private val data: ByteArray, private var at: Int, private val end: Int) {
        private var wire = 0

        fun more() = at < end

        fun field(): Int {
            val key = varint().toInt()
            wire = key and 7
            return key ushr 3
        }

        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                val b = data[at++].toInt()
                value = value or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return value
                shift += 7
            }
        }

        fun float(): Float {
            val bits =
                (data[at].toInt() and 0xFF) or
                    ((data[at + 1].toInt() and 0xFF) shl 8) or
                    ((data[at + 2].toInt() and 0xFF) shl 16) or
                    ((data[at + 3].toInt() and 0xFF) shl 24)
            at += 4
            return Float.fromBits(bits)
        }

        fun bytes(): ByteArray {
            val n = varint().toInt()
            return data.copyOfRange(at, at + n).also { at += n }
        }

        fun string() = String(bytes(), Charsets.UTF_8)

        fun message(): Proto {
            val n = varint().toInt()
            return Proto(data, at, at + n).also { at += n }
        }

        fun skip() {
            when (wire) {
                0 -> {
                    varint()
                }

                1 -> {
                    at += 8
                }

                2 -> {
                    val n = varint().toInt()
                    at += n
                }

                5 -> {
                    at += 4
                }

                else -> {
                    error("Unsupported wire type $wire")
                }
            }
        }
    }
}
