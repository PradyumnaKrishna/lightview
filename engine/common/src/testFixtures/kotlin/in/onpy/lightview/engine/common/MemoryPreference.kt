// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet

@EngineInternal
class MemoryPreference<T>(initial: T) : Preference<T> {
    private val live = MutableStateFlow(initial)

    override val value: T get() = live.value

    override suspend fun update(change: (T) -> T): T = live.updateAndGet(change)
}
