// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import android.content.Context
import `in`.onpy.lightview.engine.android.LightViewEngine
import io.flutter.plugin.common.BinaryMessenger
import kotlinx.coroutines.CoroutineScope

/** Test hooks exist in debug builds only (see src/debug); release and profile builds register none. */
internal object DebugHooks {
    @Suppress("UNUSED_PARAMETER")
    fun register(
        messenger: BinaryMessenger,
        scope: CoroutineScope,
        engine: suspend () -> LightViewEngine,
        context: Context,
    ) = Unit
}
