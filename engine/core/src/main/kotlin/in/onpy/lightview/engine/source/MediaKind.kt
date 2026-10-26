// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

/** The media types the library catalogs; every other file is ignored by the scanner. */
enum class MediaKind {
    Image,
    Video,
    ;

    companion object {
        private val imageExtensions =
            setOf(
                "jpg",
                "jpeg",
                "heic",
                "heif",
                "png",
                "webp",
                "gif",
                "avif",
                "jxl",
                "tif",
                "tiff",
                "bmp",
                // Raw formats
                "dng",
                "arw",
                "cr2",
                "cr3",
                "crw",
                "nef",
                "nrw",
                "orf",
                "raf",
                "rw2",
                "srw",
                "pef",
                "x3f",
            )
        private val videoExtensions =
            setOf(
                "mp4",
                "m4v",
                "mov",
                "3gp",
                "3g2",
                "mkv",
                "webm",
                "avi",
                "mts",
                "m2ts",
                "mpg",
                "mpeg",
                "wmv",
            )

        /** Classifies a file by extension; returns null for files that are not media. */
        fun fromName(name: String): MediaKind? {
            val extension = name.substringAfterLast('.', "").lowercase()
            return when (extension) {
                in imageExtensions -> Image
                in videoExtensions -> Video
                else -> null
            }
        }
    }
}
