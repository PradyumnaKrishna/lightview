// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import `in`.onpy.lightview.engine.library.connections.ConsentScreen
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
internal class ActivityRequests(private val activity: ComponentActivity) {
    private val consentLock = Mutex()
    private val yesLock = Mutex()
    private val documentLock = Mutex()
    private val permissionLock = Mutex()
    private val permissionsLock = Mutex()

    private var consentBack: CompletableDeferred<Unit>? = null
    private var yesAnswer: CompletableDeferred<Boolean>? = null
    private var documentAnswer: CompletableDeferred<Uri?>? = null
    private var permissionAnswer: CompletableDeferred<Boolean>? = null
    private var permissionsAnswer: CompletableDeferred<Unit>? = null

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

    /**
     * Google's consent screen in a Custom Tab, in the app's own task: the app closes it by coming
     * back to the front, which Android allows only from the task the user is looking at.
     */
    val consentScreen =
        object : ConsentScreen {
            override suspend fun show(url: String) =
                consentLock.withLock {
                    withContext(Dispatchers.Main.immediate) {
                        val back = CompletableDeferred<Unit>().also { consentBack = it }
                        var left = false
                        val returns =
                            LifecycleEventObserver { _, event ->
                                if (event == Lifecycle.Event.ON_PAUSE) left = true
                                if (event == Lifecycle.Event.ON_RESUME && left) back.complete(Unit)
                            }
                        activity.lifecycle.addObserver(returns)
                        try {
                            CustomTabsIntent.Builder().build().launchUrl(activity, url.toUri())
                            back.await()
                        } catch (_: ActivityNotFoundException) {
                            // No browser on the phone: nothing to wait for.
                        } finally {
                            activity.lifecycle.removeObserver(returns)
                            if (consentBack === back) consentBack = null
                        }
                    }
                }

            override fun dismiss() {
                activity.startActivity(
                    Intent(
                        activity,
                        activity.javaClass,
                    ).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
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
        consentBack?.complete(Unit)
        yesAnswer?.complete(false)
        documentAnswer?.complete(null)
        permissionAnswer?.complete(false)
        permissionsAnswer?.complete(Unit)
    }
}
