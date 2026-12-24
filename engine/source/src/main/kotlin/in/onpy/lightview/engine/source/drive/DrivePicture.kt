// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.drive

import `in`.onpy.lightview.engine.common.optText
import `in`.onpy.lightview.engine.source.SourceException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException

/** The picture a Google account shows itself with. Blocks on the network. */
class DrivePicture(tokens: TokenProvider, private val api: String = DRIVE_API, pacer: DrivePacer = DrivePacer.DRIVE) {
    private val drive = DriveHttp(tokens, pacer)

    /** Null when the account has none, or it can't be fetched now. */
    fun fetch(): ByteArray? =
        try {
            link()?.let(::picture)
        } catch (_: SourceException) {
            null
        } catch (_: IOException) {
            null
        }

    /** Null for a link elsewhere than Google's pictures. Its last part names the size, too small for a sharp screen. */
    private fun link(): HttpUrl? {
        val answer = drive.send(Request.Builder().url("$api/about?fields=user(photoLink)"))
        if (!answer.isSuccessful) throw drive.failure(answer)
        return drive
            .json(answer.use { it.body.bytes() })
            .optJSONObject("user")
            ?.optText("photoLink")
            ?.replace(SIZE, "=s$SIDE-c")
            ?.toHttpUrlOrNull()
            ?.takeIf { (it.isHttps && it.host.endsWith(HOST)) || it.host == api.toHttpUrlOrNull()?.host }
    }

    // The link is public, so the account's token stays out of the request.
    private fun picture(link: HttpUrl): ByteArray? =
        DriveSource.SHARED.newCall(Request.Builder().url(link).build()).execute().use { answer ->
            answer
                .takeIf { it.isSuccessful }
                ?.peekBody(MOST + 1)
                ?.bytes()
                ?.takeIf { it.size in 1..MOST }
        }

    private companion object {
        const val HOST = ".googleusercontent.com"
        const val SIDE = 192
        const val MOST = 1L shl 20
        val SIZE = Regex("=s\\d+(-c)?$")
    }
}
