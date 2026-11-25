// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.user

/**
 * In thousandths of the upright photo, not pixels, so a face keeps its box at any preview size and
 * under any detector, give or take its wobble: boxes are matched by overlap, never compared exactly.
 */
data class FaceBox(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    init {
        require(x0 in 0 until x1 && x1 <= SCALE && y0 in 0 until y1 && y1 <= SCALE) { "Not a face box: $this" }
    }

    override fun toString() = "$x0,$y0,$x1,$y1"

    companion object {
        const val SCALE = 1000

        /** Parses `x0,y0,x1,y1`, or null when [text] is not a box. */
        fun parse(text: String): FaceBox? {
            val parts = text.split(',')
            if (parts.size != 4 ||
                parts.any { p -> p.isEmpty() || p.length > 4 || !p.all { it in '0'..'9' } }
            ) {
                return null
            }
            val (x0, y0, x1, y1) = parts.map(String::toInt)
            return if (x0 < x1 && x1 <= SCALE && y0 < y1 && y1 <= SCALE) FaceBox(x0, y0, x1, y1) else null
        }
    }
}

/**
 * A face's name in the user's choices: the photo's [Fingerprint] and the face's [FaceBox],
 * written `<fingerprint>:<x0,y0,x1,y1>`. The same key names a face on every device and under
 * any model, so a confirmed or rejected face outlives regrouping, new models and restores: it
 * is matched again to whatever face the detector finds there now (`ml/People`).
 */
data class FaceKey(val fingerprint: Fingerprint, val box: FaceBox) {
    override fun toString() = "${fingerprint.hex}:$box"

    companion object {
        /** Parses a stored or imported key, or null when [text] is not one. */
        fun parse(text: String): FaceKey? {
            val fingerprint = Fingerprint.parse(text.substringBefore(':', "")) ?: return null
            val box = FaceBox.parse(text.substringAfter(':')) ?: return null
            return FaceKey(fingerprint, box)
        }
    }
}
