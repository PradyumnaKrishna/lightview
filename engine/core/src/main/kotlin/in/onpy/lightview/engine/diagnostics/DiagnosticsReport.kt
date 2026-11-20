// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.diagnostics

import `in`.onpy.lightview.engine.catalog.db.CatalogDatabase
import `in`.onpy.lightview.engine.sync.ItemKind
import `in`.onpy.lightview.engine.sync.SyncStore
import `in`.onpy.lightview.engine.user.UserData
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * A report the user shares when asking for help. It names no file and no folder, so it can
 * leave the phone; callers adding a [section] keep to the same rule.
 */
class DiagnosticsReport(title: String, generatedAt: Instant) {
    private val text = StringBuilder("$title\nGenerated ${time(generatedAt)}\n")

    fun section(heading: String, lines: List<String>): DiagnosticsReport {
        text.append('\n').append(heading).append('\n')
        (lines.ifEmpty { listOf("none") }).forEach { text.append("  ").append(it).append('\n') }
        return this
    }

    /** @param previewsSince the earliest capture time within the user's preview scope. */
    fun catalog(db: CatalogDatabase, previewsSince: Long): DiagnosticsReport {
        section(
            "Library folders",
            db.diagnosticsQueries.folders().executeAsList().mapIndexed { i, f ->
                val walk =
                    f.status?.let { status ->
                        "latest walk $status" +
                            (f.cause?.let { " ($it)" } ?: "") +
                            (f.started_at?.let { ", started ${time(it)}" } ?: "") +
                            (f.finished_at?.let { ", ended ${time(it)}" } ?: "")
                    } ?: "never walked"
                val complete = f.last_complete_at?.let { "last complete walk ${time(it)}" } ?: "no complete walk"
                "Folder ${i + 1} (${f.kind}): ${f.present} files, ${f.missing} missing; $walk; $complete"
            },
        )
        section(
            "Folders that couldn't be listed",
            db.diagnosticsQueries
                .unlistedByError()
                .executeAsList()
                .map { "${it.error}: ${it.folders}" },
        )
        val progress = db.workQueries.folderProgress(previewsSince).executeAsList()
        section(
            "Work left",
            listOf(
                "Details to read: ${progress.sumOf { it.pending }}",
                "Details unreadable: ${progress.sumOf { it.unreadable }}",
                "Thumbnails to make: ${progress.sumOf { it.pending_thumbnails }}",
                "Previews to download (in scope): ${progress.sumOf { it.pending_masters }}",
                "Tiles waiting for their preview: ${progress.sumOf { it.tiles_waiting }}",
            ),
        )
        section(
            "Problem files by class",
            db.workQueries
                .problems()
                .executeAsList()
                .groupBy {
                    listOfNotNull(
                        it.problem,
                        it.stage,
                        it.kind,
                        it.error,
                        extensionOf(it.name),
                        if (it.ignored) "ignored" else null,
                    ).joinToString(" · ")
                }.entries
                .sortedByDescending { it.value.size }
                .map { (group, rows) -> "$group: ${rows.size} (${bytes(rows.sumOf { it.size })})" },
        )
        section(
            "Downloads",
            db.downloadUsageQueries
                .recent()
                .executeAsList()
                .map { "${it.day}: ${bytes(it.bytes)}" },
        )
        return this
    }

    /**
     * Adds the sync section: whether a first sync finished, what stops writes, this device's
     * entry and copies, the other devices by number (never by name: users name them), and
     * the packs read from each, by kind.
     */
    fun sync(store: SyncStore, user: UserData): DiagnosticsReport {
        val state = user.syncState()
        val own = store.ownEntry()
        val packs = store.packs().groupBy { it.name.stream }

        fun packsOf(stream: String) =
            packs[stream]
                .orEmpty()
                .groupBy { store.itemsOf(it.name.name).firstOrNull()?.kind ?: ItemKind.Details }
                .entries
                .joinToString { (kind, some) ->
                    "${some.size} ${kind.name.lowercase()} (${bytes(some.sumOf { it.bytes })})"
                }.ifEmpty { "no packs" }
        val peers = store.peers().filter { it.stream != state.stream }
        section(
            "Sync",
            listOfNotNull(
                "On this device: ${if (state.stream.isEmpty()) "no stream" else "stream started"}, " +
                    "first sync ${if (state.page_token == null) "not finished" else "finished"}",
                "Writes stopped: ${store.stop?.let { it::class.simpleName } ?: "no"}; keys due: ${store.keysDue}",
                "Batches published: ${state.next_seq}; entry written ${own.at?.let(
                    ::time,
                ) ?: "never"} (seq ${own.seq})",
                "Copies here: " +
                    (
                        own.kept
                            ?.copies
                            .orEmpty()
                            .joinToString {
                                "${time(
                                    it.at,
                                )} ${it.level} ${bytes(it.bytes)}"
                            }.ifEmpty { "none" }
                    ),
                "Packs from here: ${packsOf(state.stream)}",
            ) +
                peers.mapIndexed { i, peer ->
                    val copy = peer.entry?.copies?.maxByOrNull { it.seq }
                    "Device ${i + 1}: app ${peer.appVersion}, last seen ${time(peer.lastSeen.toEpochMilli())}, " +
                        "newest copy ${copy?.let { time(it.at) } ?: "none"}, " +
                        "batches ${store.mergedThrough(peer.stream)} of ${peer.entry?.opsNext ?: "?"} in, " +
                        "packs ${packsOf(peer.stream)}" +
                        (if (peer.rolledBack) ", rolled back" else "")
                },
        )
        return this
    }

    override fun toString() = text.toString()

    companion object {
        fun bytes(count: Long): String {
            if (count < 1000) return "$count B"
            val units = listOf("kB", "MB", "GB", "TB")
            var value = count / 1000.0
            var unit = 0
            while (value >= 1000 && unit < units.lastIndex) {
                value /= 1000
                unit++
            }
            return String.format(Locale.ROOT, "%.1f %s", value, units[unit])
        }

        /** In UTC, so reports from any zone compare. */
        fun time(millis: Long): String = time(Instant.ofEpochMilli(millis))

        fun time(at: Instant): String = at.truncatedTo(ChronoUnit.MINUTES).toString()

        /** Tells the format without telling the name. */
        internal fun extensionOf(name: String): String {
            val extension = name.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
            return if (extension.matches(EXTENSION)) ".$extension" else "no extension"
        }

        private val EXTENSION = Regex("[a-z0-9]{1,5}")
    }
}
