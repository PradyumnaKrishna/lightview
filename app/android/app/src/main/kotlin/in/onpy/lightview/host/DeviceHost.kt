// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.PreviewScope
import `in`.onpy.lightview.engine.android.RunOutcome
import `in`.onpy.lightview.engine.android.RunTrigger
import `in`.onpy.lightview.engine.android.RunWork
import `in`.onpy.lightview.engine.android.Start
import `in`.onpy.lightview.host.device.AuthMessage
import `in`.onpy.lightview.host.device.CauseMessage
import `in`.onpy.lightview.host.device.DeviceApi
import `in`.onpy.lightview.host.device.PreviewEstimateMessage
import `in`.onpy.lightview.host.device.PreviewScopeMessage
import `in`.onpy.lightview.host.device.RunMessage
import `in`.onpy.lightview.host.device.RunOutcomeMessage
import `in`.onpy.lightview.host.device.RunTriggerMessage
import `in`.onpy.lightview.host.device.RunWorkMessage
import `in`.onpy.lightview.host.device.StorageMessage
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID
import kotlin.coroutines.resume

/** The phone and the app's own state over contract v2. */
internal class DeviceHost(private val activity: FragmentActivity, private val engine: () -> LightViewEngine) :
    DeviceApi {
    override suspend fun authenticate(reason: String): AuthMessage {
        // A phone without a screen lock has nothing to ask (decision on Hidden); any other
        // reason the prompt can't run (hardware busy) refuses rather than lets the action through.
        if (!activity.getSystemService(KeyguardManager::class.java).isDeviceSecure) return AuthMessage.UNAVAILABLE
        if (BiometricManager.from(activity).canAuthenticate(LOCKS) != BiometricManager.BIOMETRIC_SUCCESS) {
            return AuthMessage.FAILED
        }
        return suspendCancellableCoroutine { done ->
            val prompt =
                BiometricPrompt(
                    activity,
                    ContextCompat.getMainExecutor(activity),
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            if (done.isActive) done.resume(AuthMessage.PASSED)
                        }

                        // Cancelled, locked out or failed for good; a single wrong finger only retries.
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            if (done.isActive) done.resume(AuthMessage.FAILED)
                        }
                    },
                )
            prompt.authenticate(
                BiometricPrompt.PromptInfo
                    .Builder()
                    .setTitle(reason)
                    .setAllowedAuthenticators(LOCKS)
                    .build(),
            )
            done.invokeOnCancellation { prompt.cancelAuthentication() }
        }
    }

    /** Screens asking for the secure flag: it stays while any does, so one leaving can't clear another's. */
    private var secureScreens = 0

    override fun setSecureScreen(on: Boolean) {
        secureScreens = (secureScreens + if (on) 1 else -1).coerceAtLeast(0)
        if (secureScreens > 0) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private var pendingClear: Pair<ClipboardManager.OnPrimaryClipChangedListener, Runnable>? = null

    private val main = Handler(Looper.getMainLooper())

    override fun copySecret(text: String) {
        // The application context, so no screen is held for the minute.
        val clipboard = activity.applicationContext.getSystemService(ClipboardManager::class.java)
        val token = UUID.randomUUID().toString()
        val clip =
            ClipData.newPlainText(null, text).apply {
                description.extras =
                    PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        putString(SECRET_TOKEN, token)
                    }
            }
        pendingClear?.let { (watch, clear) ->
            clipboard.removePrimaryClipChangedListener(watch)
            main.removeCallbacks(clear)
        }
        clipboard.setPrimaryClip(clip)
        // A change is posted later and may be this very copy, so it counts only once the clipboard no longer holds
        // it. In the background the clipboard can't be read (Android 10+): a change then is someone else's copy.
        var replaced = false
        val watch =
            ClipboardManager.OnPrimaryClipChangedListener {
                if (clipboard.primaryClipDescription?.extras?.getString(SECRET_TOKEN) != token) replaced = true
            }
        val clear =
            Runnable {
                clipboard.removePrimaryClipChangedListener(watch)
                pendingClear = null
                if (!replaced) clipboard.clearPrimaryClip()
            }
        clipboard.addPrimaryClipChangedListener(watch)
        pendingClear = watch to clear
        main.postDelayed(clear, SECRET_KEPT_MS)
    }

    override fun appVersion(): String =
        activity.packageManager
            .getPackageInfo(activity.packageName, 0)
            .versionName
            .orEmpty()

    // Always the chooser, so the user picks where the report goes each time.
    override suspend fun shareDiagnostics(preface: String) {
        val file = io { engine().diagnostics(preface) }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        val send =
            Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "Light View diagnostics")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        activity.startActivity(Intent.createChooser(send, null))
    }

    override suspend fun storage(): StorageMessage {
        val use = io { engine().storage() }
        return StorageMessage(
            previews = use.previewBytes,
            thumbnails = use.thumbnailBytes,
            details = use.detailBytes,
            catalog = use.catalogBytes,
            originalCache = use.originalCacheBytes,
            other = use.otherBytes,
        )
    }

    override suspend fun clearOriginalCache(): Long = io { engine().clearOriginalCache() }

    override suspend fun previewEstimates(): List<PreviewEstimateMessage> =
        io { engine().previewEstimates() }.map {
            PreviewEstimateMessage(
                scope =
                    when (it.scope) {
                        PreviewScope.All -> PreviewScopeMessage.ALL
                        PreviewScope.LastYear -> PreviewScopeMessage.LAST_YEAR
                        PreviewScope.Opened -> PreviewScopeMessage.OPENED_ONLY
                    },
                items = it.items,
                downloadBytes = it.downloadBytes,
                storageBytes = it.storageBytes,
                days = it.days,
            )
        }

    override suspend fun downloadPreviewsNow(): CauseMessage? =
        when (io { engine().downloadPreviewsNow() }) {
            Start.Started -> null
            Start.SignedOut -> CauseMessage.SIGNED_OUT
        }

    override suspend fun runs(): List<RunMessage> =
        io { engine().reliability.runs() }.map {
            RunMessage(
                work =
                    when (it.work) {
                        RunWork.Indexing -> RunWorkMessage.INDEXING
                        RunWork.Previews -> RunWorkMessage.PREVIEWS
                        RunWork.Sync -> RunWorkMessage.SYNC
                        RunWork.Pipeline -> RunWorkMessage.PIPELINE
                    },
                trigger =
                    when (it.trigger) {
                        RunTrigger.Periodic -> RunTriggerMessage.PERIODIC
                        RunTrigger.Charger -> RunTriggerMessage.CHARGER
                        RunTrigger.Now -> RunTriggerMessage.NOW
                        RunTrigger.Asked -> RunTriggerMessage.ASKED
                        RunTrigger.FollowUp -> RunTriggerMessage.FOLLOW_UP
                        RunTrigger.Job -> RunTriggerMessage.JOB
                        RunTrigger.Other -> RunTriggerMessage.OTHER
                    },
                outcome =
                    when (it.outcome) {
                        RunOutcome.Finished -> RunOutcomeMessage.FINISHED
                        RunOutcome.TimeUp -> RunOutcomeMessage.TIME_UP
                        RunOutcome.Offline -> RunOutcomeMessage.OFFLINE
                        RunOutcome.Stopped -> RunOutcomeMessage.STOPPED
                        RunOutcome.Failed -> RunOutcomeMessage.FAILED
                        RunOutcome.Running -> RunOutcomeMessage.RUNNING
                        RunOutcome.Paused -> RunOutcomeMessage.PAUSED
                    },
                started = it.startedAt.toEpochMilli(),
                tookMs = it.took.toMillis(),
                times = it.times.toLong(),
            )
        }

    private companion object {
        const val SECRET_KEPT_MS = 60_000L

        /** Names the secret this app copied, in its clip's extras, so its own copy isn't taken for another's. */
        const val SECRET_TOKEN = "in.onpy.lightview.secret"

        const val LOCKS = BIOMETRIC_STRONG or DEVICE_CREDENTIAL
    }
}
