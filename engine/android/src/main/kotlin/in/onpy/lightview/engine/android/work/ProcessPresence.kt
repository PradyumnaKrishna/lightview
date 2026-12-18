// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import `in`.onpy.lightview.engine.work.AppPresence

// As Android reports it the moment the app comes and goes.
internal val ProcessPresence =
    AppPresence {
        ProcessLifecycleOwner
            .get()
            .lifecycle.currentState
            .isAtLeast(Lifecycle.State.STARTED)
    }
