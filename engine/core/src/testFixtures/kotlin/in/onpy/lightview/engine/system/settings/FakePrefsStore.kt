// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet

class FakePrefsStore(saved: EngineSettings = EngineSettings()) : PrefsStore {
    private val stored = MutableStateFlow(saved)

    override fun load(): EngineSettings = stored.value

    override suspend fun update(transform: (EngineSettings) -> EngineSettings): EngineSettings =
        stored.updateAndGet(transform)
}
