// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Registered while the activity is created, as the Activity Result API requires. A screen asked for while one is
 * open answers the earlier request with null, as [close] does, so waiting calls return instead of hanging.
 */
internal class ActivityRequests(activity: ComponentActivity) {
    private var consentAnswer: CompletableDeferred<Intent?>? = null
    private var documentAnswer: CompletableDeferred<Uri?>? = null
    private var permissionAnswer: CompletableDeferred<Boolean>? = null

    private val consents =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            consentAnswer?.complete(it.data.takeIf { _ -> it.resultCode == Activity.RESULT_OK })
        }
    private val documents =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { documentAnswer?.complete(it) }
    private val permissions =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            permissionAnswer?.complete(it)
        }

    /** Null when the user closed the screen. */
    suspend fun consent(sender: IntentSender): Intent? =
        withContext(Dispatchers.Main.immediate) {
            consentAnswer?.complete(null)
            val answer = CompletableDeferred<Intent?>().also { consentAnswer = it }
            consents.launch(IntentSenderRequest.Builder(sender).build())
            answer.await()
        }

    /** [types] are MIME types, `*` allowed. Null when none was picked. */
    suspend fun document(vararg types: String): Uri? =
        withContext(Dispatchers.Main.immediate) {
            documentAnswer?.complete(null)
            val answer = CompletableDeferred<Uri?>().also { documentAnswer = it }
            documents.launch(arrayOf(*types))
            answer.await()
        }

    suspend fun permission(permission: String): Boolean =
        withContext(Dispatchers.Main.immediate) {
            permissionAnswer?.complete(false)
            val answer = CompletableDeferred<Boolean>().also { permissionAnswer = it }
            permissions.launch(permission)
            answer.await()
        }

    fun close() {
        consentAnswer?.complete(null)
        documentAnswer?.complete(null)
        permissionAnswer?.complete(false)
    }
}
