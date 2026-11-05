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

/**
 * Screens the hosts show for an answer: Google's consent and the system file picker.
 * Registered while the activity is created, as the Activity Result API requires. A
 * screen asked for while one is open answers the earlier request with null, as
 * [close] does when the activity goes: its waiting call returns instead of hanging.
 */
internal class ActivityRequests(activity: ComponentActivity) {
    private var consentAnswer: CompletableDeferred<Intent?>? = null
    private var documentAnswer: CompletableDeferred<Uri?>? = null

    private val consents =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            consentAnswer?.complete(it.data.takeIf { _ -> it.resultCode == Activity.RESULT_OK })
        }
    private val documents =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { documentAnswer?.complete(it) }

    /** Shows [sender]'s screen; its result, or null when the user closed it. */
    suspend fun consent(sender: IntentSender): Intent? {
        consentAnswer?.complete(null)
        val answer = CompletableDeferred<Intent?>().also { consentAnswer = it }
        consents.launch(IntentSenderRequest.Builder(sender).build())
        return answer.await()
    }

    /** Asks for a file of [types] (MIME, `*` allowed) to read; null when none was picked. */
    suspend fun document(vararg types: String): Uri? {
        documentAnswer?.complete(null)
        val answer = CompletableDeferred<Uri?>().also { documentAnswer = it }
        documents.launch(arrayOf(*types))
        return answer.await()
    }

    /** Answers what is still waiting with null: the activity is going. */
    fun close() {
        consentAnswer?.complete(null)
        documentAnswer?.complete(null)
    }
}
