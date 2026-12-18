// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.settings

internal object NoEffects : SettingsEffects {
    override suspend fun changed(before: EngineSettings, after: EngineSettings) = Unit

    override suspend fun reconcile(current: EngineSettings) = Unit
}
