// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.phone

import android.content.Context
import android.database.ContentObserver
import `in`.onpy.lightview.engine.android.notices.PhoneAccessNotice
import `in`.onpy.lightview.engine.android.platform.EngineLog
import `in`.onpy.lightview.engine.android.work.PhoneJobService
import `in`.onpy.lightview.engine.library.scan.PhoneIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTimedValue

/**
 * Runs [PhoneIndex] whenever Android's media store changes: an observer while the process lives, and
 * a content-trigger job ([PhoneJobService]) that starts the process when it doesn't. A change asked
 * for during an update stops it within one file, so the newest photo is never behind a long read.
 * It owns the phone's access notice, cleared when the phone's photos leave the library.
 */
internal class PhoneWatch(
    private val context: Context,
    private val index: PhoneIndex,
    private val started: suspend () -> Unit,
    private val updated: () -> Unit,
) {
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private val asked = AtomicBoolean()

    private val reselected = AtomicBoolean()

    private val notice = PhoneAccessNotice(context)

    // Whether the last update found the phone's photos in the library, so their notice is cleared once, as they leave.
    @Volatile private var hadPhone = false

    private val observer =
        object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = changed()
        }

    /** After the phone's media or the app's access to it changed. */
    fun changed(reselected: Boolean = false) {
        if (reselected) this.reselected.set(true)
        asked.set(true)
        wake.trySend(Unit)
    }

    /** Once per process, in the app's [scope], as the watch lasts as long as the process. */
    fun start(scope: CoroutineScope) {
        // Photos and videos only: the files collection also notifies for every document and song.
        for (uri in PhoneJobService.WATCHED) context.contentResolver.registerContentObserver(uri, true, observer)
        scope.launch {
            for (ignored in wake) {
                // At once, as most often it is one photo; a copy of many files, which notifies for each, settles
                // between the updates.
                updateNow()
                // What arrived during it was read by its own loop; one after its last look is kept.
                wake.tryReceive()
                if (asked.get()) wake.trySend(Unit)
            }
        }
        // At once, for a photo taken just before the app opened; each file read yields to the first screen's.
        changed()
    }

    /**
     * Updates until no change is waiting: the job's process may be frozen as soon as the job ends,
     * before the observer's own update runs.
     */
    suspend fun updateNow() {
        while (true) {
            asked.set(false)
            update()
            if (!asked.get()) return
            delay(SETTLE)
        }
    }

    /** For the job: whether to keep it, as only a library with the phone's photos needs it. */
    fun wanted(): Boolean = index.hasPhone()

    private suspend fun update() {
        try {
            // Before the engine starts: a library without the phone's photos needs no job, and no access notice.
            if (!index.hasPhone()) {
                PhoneJobService.cancel(context)
                if (hadPhone) notice.show(null)
                hadPhone = false
                return
            }
            hadPhone = true
            PhoneJobService.ensureScheduled(context)
            started()
            val (failed, took) =
                measureTimedValue {
                    index.update(reselected = reselected.getAndSet(false)) { !asked.get() }
                }
            EngineLog.debug("phone: updated in ${took.inWholeMilliseconds} ms")
            // The next change, or access given back, tries again.
            failed?.let { EngineLog.warn("phone: a folder couldn't be read: ${it.name}") }
            updated()
            notice.show(failed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The next change tries again.
            EngineLog.error("phone update failed", e)
        }
    }

    private companion object {
        val SETTLE = 300.milliseconds
    }
}
