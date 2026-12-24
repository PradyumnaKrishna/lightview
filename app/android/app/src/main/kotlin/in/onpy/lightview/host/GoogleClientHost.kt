// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.content.ContentResolver
import `in`.onpy.lightview.engine.library.connections.ClientFile
import `in`.onpy.lightview.engine.library.connections.GoogleClient
import `in`.onpy.lightview.host.googleclient.ClientImportMessage
import `in`.onpy.lightview.host.googleclient.GoogleClientApi
import `in`.onpy.lightview.host.googleclient.GoogleClientMessage

internal class GoogleClientHost(
    private val engine: EngineCalls,
    private val requests: ActivityRequests,
    private val resolver: ContentResolver,
) : GoogleClientApi {
    override suspend fun googleClient(): GoogleClientMessage? =
        engine {
            drive.client()
        }?.let { GoogleClientMessage(it.id) }

    override suspend fun importGoogleClient(): ClientImportMessage {
        val uri =
            requests.document("application/json", "text/*", "application/octet-stream")
                ?: return ClientImportMessage.CANCELLED
        val text = engine { resolver.readSmall(uri) } ?: return ClientImportMessage.UNREADABLE
        return when (val file = GoogleClient.parse(text)) {
            is ClientFile.Valid -> ClientImportMessage.IMPORTED.also { engine { drive.setClient(file.client) } }
            ClientFile.NotDesktop -> ClientImportMessage.NOT_DESKTOP
            ClientFile.Unreadable -> ClientImportMessage.UNREADABLE
        }
    }

    override suspend fun setGoogleClient(id: String, secret: String): Boolean {
        val client = GoogleClient.of(id, secret) ?: return false
        engine { drive.setClient(client) }
        return true
    }

    override suspend fun forgetGoogleClient() = engine { drive.setClient(null) }
}
