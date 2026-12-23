// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.models
import `in`.onpy.lightview.engine.common.EngineInternal
import `in`.onpy.lightview.engine.common.toHex
import java.io.File
import java.security.MessageDigest

/**
 * Owns the invariant **a pack is installed only when every file is present and matches its pinned hash**:
 * files are checked in a staging folder and moved into place with one rename. A staging folder outlives
 * the process, so a download resumes from what it holds, until the pack installs, [discard] drops it, or
 * the pack is no longer offered. Not thread-safe: one install at a time.
 */
@EngineInternal
class Models(private val root: File, private val packs: List<ModelPack>) {
    sealed interface State {
        data object Off : State

        /** [installedAt] tells installs apart: downloading again gives a new one. */
        data class On(val pack: ModelPack, val files: Map<Role, File>, val installedAt: Long) : State

        data class Broken(val pack: ModelPack, val reason: String) : State
    }

    sealed interface Install {
        data object Installed : Install

        data class Missing(val file: String) : Install

        data class HashMismatch(val file: String) : Install

        /** A rename on the packs' own volume failed: the component is as it was. */
        data class NotMoved(val file: File) : Install
    }

    fun state(pack: ModelPack): State {
        val dir = folderOf(pack)
        if (!dir.isDirectory) return State.Off
        File(dir, BROKEN).takeIf { it.isFile }?.let { return State.Broken(pack, it.readText()) }
        val files = pack.models.associate { it.role to File(dir, it.file) }
        // Checked in full when installed; here only that nothing went missing since.
        val changed = pack.models.firstOrNull { File(dir, it.file).length() != it.bytes }
        return if (changed == null) {
            State.On(pack, files, dir.lastModified())
        } else {
            State.Broken(pack, "${changed.file} is missing or changed")
        }
    }

    /** On the same volume as the installed packs, so [install] can move it with one rename. */
    fun staging(pack: ModelPack): File = staged(pack).apply { check(isDirectory || mkdirs()) { "Cannot create $this" } }

    /** [staging]'s folder, which may not exist. */
    fun staged(pack: ModelPack): File = File(root, STAGING + folderOf(pack).name)

    fun discard(pack: ModelPack) {
        staged(pack).deleteRecursively()
    }

    fun install(pack: ModelPack, staged: File): Install {
        val outcome =
            pack.models.firstNotNullOfOrNull { model ->
                val file = File(staged, model.file)
                when {
                    !file.isFile -> Install.Missing(model.file)
                    sha256(file) != model.sha256 -> Install.HashMismatch(model.file)
                    else -> null
                }
            }
        if (outcome != null) {
            staged.deleteRecursively()
            return outcome
        }
        // Only the pack's files: anything else the download left goes.
        staged
            .listFiles()
            .orEmpty()
            .filter { f ->
                pack.models.none { it.file == f.name }
            }.forEach { it.deleteRecursively() }
        // The installed copy steps aside first and comes back if the move fails, so a failed
        // install leaves the component as it was.
        val target = folderOf(pack)
        val previous = File(root, "$STAGING${pack.id}-previous").apply { deleteRecursively() }
        if (target.isDirectory && !target.renameTo(previous)) return Install.NotMoved(target)
        if (!staged.renameTo(target)) {
            previous.renameTo(target)
            return Install.NotMoved(staged)
        }
        previous.deleteRecursively()
        removeFolders(setOf(pack.id), except = setOf(target))
        return Install.Installed
    }

    /**
     * Marks [State.Broken] only when the files no longer match their pins: otherwise the runtime is at
     * fault, and the same bytes again would not help.
     */
    fun markBrokenIfDamaged(pack: ModelPack, reason: String): Boolean {
        val dir = folderOf(pack)
        if (!dir.isDirectory || intact(pack)) return false
        File(dir, BROKEN).writeText(reason.take(MAX_REASON))
        return true
    }

    fun bytesOnDisk(pack: ModelPack): Long = folderOf(pack).walk().filter { it.isFile }.sumOf { it.length() }

    /** Its analysis is the caller's to forget. */
    fun remove(component: Component) =
        removeFolders(
            packs
                .filter { it.component == component }
                .map { it.id }
                .toSet(),
        )

    /** That version only: [cleanUp] removes the others. */
    fun remove(pack: ModelPack) {
        folderOf(pack).deleteRecursively()
    }

    fun intact(pack: ModelPack): Boolean {
        val dir = folderOf(pack)
        return pack.models.all {
            File(dir, it.file).let { f -> f.isFile && sha256(f) == it.sha256 }
        }
    }

    /**
     * Call once when the engine opens, before any install: an install's set-aside copy is removed too.
     * What was found with a superseded pack stays.
     */
    fun cleanUp() {
        val current = packs.flatMap { listOf(folderOf(it).name, staged(it).name) }.toSet()
        // A pack renamed across releases keeps its already-downloaded files if every file matches its pin.
        val candidates =
            root
                .listFiles()
                .orEmpty()
                .filter {
                    it.isDirectory && !it.name.startsWith(STAGING) && !File(it, BROKEN).isFile &&
                        it.name !in current
                }
        for (pack in packs) {
            val target = folderOf(pack)
            if (target.isDirectory || candidates.isEmpty()) continue
            candidates
                .firstOrNull { dir ->
                    dir.isDirectory &&
                        idOf(dir) != pack.id &&
                        pack.models.all { m ->
                            File(dir, m.file).let { f -> f.isFile && f.length() == m.bytes && sha256(f) == m.sha256 }
                        }
                }?.renameTo(target)
        }
        root
            .listFiles()
            .orEmpty()
            .filter { it.name !in current }
            .forEach { it.deleteRecursively() }
    }

    private fun removeFolders(ids: Set<String>, except: Set<File> = emptySet()) {
        root
            .listFiles()
            .orEmpty()
            .filter { f -> f !in except && idOf(f) in ids }
            .forEach { it.deleteRecursively() }
    }

    private fun idOf(folder: File): String? = FOLDER.matchEntire(folder.name)?.groupValues?.get(1)

    private fun folderOf(pack: ModelPack) = File(root, "${pack.id}-v${pack.version}")

    companion object {
        /** Prefix of staging folders: never a pack's, as pack ids start with a letter or digit. */
        private const val STAGING = ".staging-"

        private const val BROKEN = ".broken"

        private val FOLDER = Regex("(.+)-v\\d+")

        private const val MAX_REASON = 300

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().toHex()
        }
    }
}
