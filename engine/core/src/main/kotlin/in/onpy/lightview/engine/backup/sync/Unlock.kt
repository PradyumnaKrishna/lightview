// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync

import `in`.onpy.lightview.engine.backup.sync.crypto.TurnOnRefusal
import `in`.onpy.lightview.engine.source.SourceError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** [request] reads nothing on Drive and derives no key: the pipeline's Keys stage [settle]s it. */
class Unlock {
    sealed interface State {
        data object Asked : State

        /**
         * [firstJoin]: this device joined a library it was never part of, so its collections and
         * kept data come from Drive.
         */
        data class On(val created: Boolean, val firstJoin: Boolean = false) : State

        data class NeedsKey(val libraryExists: Boolean, val wrong: Boolean) : State

        data class Refused(val refusal: TurnOnRefusal) : State

        data class Failed(val error: SourceError) : State
    }

    private val current = MutableStateFlow<State?>(null)

    /** Null when it wasn't asked for, or was cancelled. */
    val state: StateFlow<State?> = current.asStateFlow()

    fun request() {
        current.value = State.Asked
    }

    fun cancel() {
        current.value = null
    }

    fun settle(state: State) {
        current.value = state
    }
}
