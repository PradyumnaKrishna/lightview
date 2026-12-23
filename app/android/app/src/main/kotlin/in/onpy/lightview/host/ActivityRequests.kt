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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Registered while the activity is created, as the Activity Result API requires. Each launcher is
 * serialized with a mutex so a late result from an open system dialog can never resolve a newer
 * request; [close] completes any waiting request so nothing hangs when the activity finishes.
 */
internal class ActivityRequests(activity: ComponentActivity) {
    private val consentLock = Mutex()
    private val yesLock = Mutex()
    private val documentLock = Mutex()
    private val permissionLock = Mutex()
    private val permissionsLock = Mutex()

    private var consentAnswer: CompletableDeferred<Intent?>? = null
    private var yesAnswer: CompletableDeferred<Boolean>? = null
    private var documentAnswer: CompletableDeferred<Uri?>? = null
    private var permissionAnswer: CompletableDeferred<Boolean>? = null
    private var permissionsAnswer: CompletableDeferred<Unit>? = null

    private val consents =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            // Pass the Intent through even on RESULT_CANCELED: Play Services carries error Status
            // parcels inside it, and getAuthorizationResultFromIntent distinguishes cancel from failure.
            consentAnswer?.complete(it.data)
        }
    private val questions =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            yesAnswer?.complete(it.resultCode == Activity.RESULT_OK)
        }
    private val documents =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { documentAnswer?.complete(it) }
    private val permissions =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            permissionAnswer?.complete(it)
        }
    private val permissionSets =
        activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permissionsAnswer?.complete(Unit)
        }

    /** Null when the user closed the screen. */
    suspend fun consent(sender: IntentSender): Intent? =
        consentLock.withLock {
            withContext(Dispatchers.Main.immediate) {
                val answer = CompletableDeferred<Intent?>().also { consentAnswer = it }
                try {
                    consents.launch(IntentSenderRequest.Builder(sender).build())
                    answer.await()
                } finally {
                    if (consentAnswer === answer) consentAnswer = null
                }
            }
        }

    /** Android's own question (a trash request): true when the user said yes. */
    suspend fun answered(sender: IntentSender): Boolean =
        yesLock.withLock {
            withContext(Dispatchers.Main.immediate) {
                val answer = CompletableDeferred<Boolean>().also { yesAnswer = it }
                try {
                    questions.launch(IntentSenderRequest.Builder(sender).build())
                    answer.await()
                } finally {
                    if (yesAnswer === answer) yesAnswer = null
                }
            }
        }

    /** [types] are MIME types, `*` allowed. Null when none was picked. */
    suspend fun document(vararg types: String): Uri? =
        documentLock.withLock {
            withContext(Dispatchers.Main.immediate) {
                val answer = CompletableDeferred<Uri?>().also { documentAnswer = it }
                try {
                    documents.launch(arrayOf(*types))
                    answer.await()
                } finally {
                    if (documentAnswer === answer) documentAnswer = null
                }
            }
        }

    suspend fun permission(permission: String): Boolean =
        permissionLock.withLock {
            withContext(Dispatchers.Main.immediate) {
                val answer = CompletableDeferred<Boolean>().also { permissionAnswer = it }
                try {
                    permissions.launch(permission)
                    answer.await()
                } finally {
                    if (permissionAnswer === answer) permissionAnswer = null
                }
            }
        }

    /** Returns once Android's dialog closes; what was granted is read from the permissions themselves. */
    suspend fun permissions(permissions: List<String>) =
        permissionsLock.withLock {
            withContext(Dispatchers.Main.immediate) {
                val answer = CompletableDeferred<Unit>().also { permissionsAnswer = it }
                try {
                    permissionSets.launch(permissions.toTypedArray())
                    answer.await()
                } finally {
                    if (permissionsAnswer === answer) permissionsAnswer = null
                }
            }
        }

    fun close() {
        consentAnswer?.complete(null)
        yesAnswer?.complete(false)
        documentAnswer?.complete(null)
        permissionAnswer?.complete(false)
        permissionsAnswer?.complete(Unit)
    }
}
