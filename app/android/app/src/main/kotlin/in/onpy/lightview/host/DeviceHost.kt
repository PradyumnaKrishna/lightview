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
import androidx.fragment.app.FragmentActivity
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.PreviewScope
import `in`.onpy.lightview.engine.android.RunOutcome
import `in`.onpy.lightview.engine.android.RunWork
import `in`.onpy.lightview.engine.android.Start
import `in`.onpy.lightview.engine.work.Activity
import `in`.onpy.lightview.host.device.ActivityMessage
import `in`.onpy.lightview.host.device.AuthMessage
import `in`.onpy.lightview.host.device.CauseMessage
import `in`.onpy.lightview.host.device.DeviceApi
import `in`.onpy.lightview.host.device.PreviewEstimateMessage
import `in`.onpy.lightview.host.device.PreviewScopeMessage
import `in`.onpy.lightview.host.device.RunMessage
import `in`.onpy.lightview.host.device.RunOutcomeMessage
import `in`.onpy.lightview.host.device.RunWorkMessage
import `in`.onpy.lightview.host.device.StorageMessage
import `in`.onpy.lightview.host.device.WorkDoneMessage
import `in`.onpy.lightview.host.device.WorkNowMessage
import `in`.onpy.lightview.host.device.WorkResultMessage
import `in`.onpy.lightview.host.device.WorkStageMessage
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.system.exitProcess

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

    override fun setSecureScreen(on: Boolean) {
        if (on) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    // A staged restore replaces the library as the engine starts: a new process starts it.
    override fun restart() {
        val launch = activity.packageManager.getLaunchIntentForPackage(activity.packageName) ?: return
        activity.startActivity(Intent.makeRestartActivityTask(launch.component))
        exitProcess(0)
    }

    override fun copySecret(text: String) {
        val clipboard = activity.getSystemService(ClipboardManager::class.java)
        val clip =
            ClipData.newPlainText(null, text).apply {
                description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            }
        clipboard.setPrimaryClip(clip)
        // Cleared after a minute, unless something else was copied meanwhile.
        Handler(Looper.getMainLooper()).postDelayed({
            if (clipboard.primaryClip?.getItemAt(0)?.text == text) clipboard.clearPrimaryClip()
        }, SECRET_KEPT_MS)
    }

    override fun appVersion(): String =
        activity.packageManager
            .getPackageInfo(activity.packageName, 0)
            .versionName
            .orEmpty()

    override suspend fun diagnostics(): String = engine().diagnostics()

    override suspend fun storage(): StorageMessage {
        val use = engine().storage()
        return StorageMessage(
            previews = use.previewBytes,
            thumbnails = use.thumbnailBytes,
            details = use.detailBytes,
            catalog = use.catalogBytes,
            originalCache = use.originalCacheBytes,
            other = use.otherBytes,
        )
    }

    override suspend fun clearOriginalCache(): Long = engine().clearOriginalCache()

    override suspend fun previewEstimates(): List<PreviewEstimateMessage> =
        engine().previewEstimates().map {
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
        when (engine().downloadPreviewsNow()) {
            Start.Started -> null
            Start.SignedOut -> CauseMessage.SIGNED_OUT
        }

    override suspend fun runs(): List<RunMessage> =
        engine().reliability.runs().map {
            RunMessage(
                work =
                    when (it.work) {
                        RunWork.Indexing -> RunWorkMessage.INDEXING
                        RunWork.Previews -> RunWorkMessage.PREVIEWS
                    },
                trigger = it.trigger,
                outcome =
                    when (it.outcome) {
                        RunOutcome.Finished -> RunOutcomeMessage.FINISHED
                        RunOutcome.TimeUp -> RunOutcomeMessage.TIME_UP
                        RunOutcome.Offline -> RunOutcomeMessage.OFFLINE
                        RunOutcome.Stopped -> RunOutcomeMessage.STOPPED
                        RunOutcome.Failed -> RunOutcomeMessage.FAILED
                        RunOutcome.Running -> RunOutcomeMessage.RUNNING
                    },
                started = it.startedAt.toEpochMilli(),
                tookMs = it.took.toMillis(),
                times = it.times.toLong(),
            )
        }

    override fun activity(): ActivityMessage {
        val now = Instant.now()
        val snapshot = engine().activity.snapshot()
        return ActivityMessage(
            now =
                snapshot.inFlight.map {
                    WorkNowMessage(
                        stage = it.stage.toMessage(),
                        name = it.name,
                        bytes = it.bytesRead,
                        total = it.totalBytes,
                        elapsedMs = Duration.between(it.startedAt, now).toMillis(),
                    )
                },
            recent =
                snapshot.recent.map {
                    WorkDoneMessage(
                        name = it.work.name,
                        result =
                            when (it.outcome) {
                                Activity.Outcome.Done -> WorkResultMessage.DONE
                                Activity.Outcome.Failed -> WorkResultMessage.FAILED
                                Activity.Outcome.Stopped -> WorkResultMessage.STOPPED
                            },
                        at = it.finishedAt.toEpochMilli(),
                        detail = it.detail,
                    )
                },
        )
    }

    private fun Activity.Stage.toMessage() =
        when (this) {
            Activity.Stage.Listing -> WorkStageMessage.LISTING
            Activity.Stage.Details -> WorkStageMessage.READING_DETAILS
            Activity.Stage.Preview -> WorkStageMessage.DOWNLOADING_PREVIEW
            Activity.Stage.Opening -> WorkStageMessage.OPENING
        }

    private companion object {
        const val SECRET_KEPT_MS = 60_000L

        const val LOCKS = BIOMETRIC_STRONG or DEVICE_CREDENTIAL
    }
}
