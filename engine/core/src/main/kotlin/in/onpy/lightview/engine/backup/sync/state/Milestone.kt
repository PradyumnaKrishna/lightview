// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup.sync.state

/**
 * Told once per library, never per run, so turning sync off and on in the same library doesn't tell
 * it again. An [awaited] one is reached only after [SyncStore.await].
 */
enum class Milestone(val wire: String, val awaited: Boolean) {
    CollectionsReady("collectionsReady", awaited = true),

    /** Settled untold when there was nothing to fetch. */
    ContentsRestored("contentsRestored", awaited = true),

    BackedUp("backedUp", awaited = false),
}
