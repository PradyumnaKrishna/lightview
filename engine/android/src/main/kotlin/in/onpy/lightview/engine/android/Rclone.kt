// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.source.RcloneConfigCheck
import `in`.onpy.lightview.rcbridge.ConfigSaver
import `in`.onpy.lightview.rcbridge.Rcbridge

/**
 * The rclone config the bridge reads with: imported once, kept in [store], and loaded
 * into the bridge before the first rclone folder is read. Changes rclone makes (a
 * refreshed Google token) go back to the store.
 */
internal class Rclone(private val store: RcloneConfigStore) {
    private val lock = Any()
    private var loaded = false

    /** Checks [text], and keeps and loads it when it has a usable remote. */
    fun import(text: String): RcloneConfigCheck.Result =
        RcloneConfigCheck.check(text).also { result ->
            if (result is RcloneConfigCheck.Result.Valid) {
                synchronized(lock) {
                    store.save(text)
                    load(text)
                }
            }
        }

    /** Loads the kept config into the bridge if it is not yet; false when there is none. */
    fun ensureLoaded(): Boolean =
        synchronized(lock) {
            if (loaded) return true
            val text = store.load() ?: return false
            load(text)
            true
        }

    /** Drive remotes of the imported config without a Google client of their own; empty without a config. */
    fun remotesWithoutOwnClient(): List<String> =
        store.load()?.let(RcloneConfigCheck::remotesWithoutOwnClient).orEmpty()

    /** Which Google client each Drive remote of the kept config uses ([RcloneConfigCheck.driveClients]); empty without one. */
    fun driveClients(): List<String> = store.load()?.let(RcloneConfigCheck::driveClients).orEmpty()

    /** The usable remotes of the kept config, or none. */
    fun remotes(): List<String> =
        (store.load()?.let(RcloneConfigCheck::check) as? RcloneConfigCheck.Result.Valid)?.remotes.orEmpty()

    /** Deletes the kept config and empties the bridge's copy. */
    fun forget() =
        synchronized(lock) {
            store.delete()
            Rcbridge.loadConfig("", null)
            loaded = false
        }

    private fun load(text: String) {
        Rcbridge.loadConfig(text, ConfigSaver { store.save(it) })
        loaded = true
    }
}
