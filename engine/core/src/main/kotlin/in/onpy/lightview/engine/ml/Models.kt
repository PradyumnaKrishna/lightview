// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import `in`.onpy.lightview.engine.io.toHex
import java.io.File
import java.security.MessageDigest

/**
 * Owns the invariant **a pack is installed only when every file is present and matches its pinned hash**:
 * files are checked in a staging folder and moved into place with one rename; a staging folder a dead
 * process left is removed by [cleanUp]. Not thread-safe: the fetcher installs one at a time.
 */
class Models(private val root: File, private val catalog: ModelCatalog) {
    sealed interface State {
        /** Not installed. */
        data object Off : State

        /** [installedAt] tells installs apart: downloading again gives a new one. */
        data class On(val pack: ModelPack, val files: Map<Role, File>, val installedAt: Long) : State

        data class Broken(val pack: ModelPack, val reason: String) : State
    }

    /** How an [install] ended. */
    sealed interface Install {
        data object Installed : Install

        data class Missing(val file: String) : Install

        data class HashMismatch(val file: String) : Install
    }

    /** [component]'s state now, from the files on disk. */
    fun state(component: Component): State {
        val pack = catalog.packFor(component)
        val dir = folderOf(pack)
        if (!dir.isDirectory) return State.Off
        File(dir, BROKEN).takeIf { it.isFile }?.let { return State.Broken(pack, it.readText()) }
        val files = pack.models.associate { it.role to File(dir, it.file) }
        // Checked in full when installed; here only that nothing went missing since.
        val changed = pack.models.firstOrNull { File(dir, it.file).length() != it.bytes }
        return if (changed ==
            null
        ) {
            State.On(pack, files, dir.lastModified())
        } else {
            State.Broken(pack, "${changed.file} is missing or changed")
        }
    }

    /** On the same volume as the installed packs, so [install] can move it with one rename. */
    fun staging(pack: ModelPack): File =
        File(root, "$STAGING${pack.id}-v${pack.version}").apply {
            deleteRecursively()
            check(mkdirs()) { "Cannot create $this" }
        }

    /**
     * Checks every file of [pack] in [staged] against its pinned hash and, when all match,
     * moves the folder into place in one rename, replacing any installed copy (a broken
     * one, or an older version). On any other outcome [staged] is deleted and nothing
     * installed changes.
     */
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
        // Only the pack's files: anything else the download left (a zip's other entries) goes.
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
        if (target.isDirectory) check(target.renameTo(previous)) { "Cannot set $target aside" }
        if (!staged.renameTo(target)) {
            previous.renameTo(target)
            error("Cannot move $staged into place")
        }
        previous.deleteRecursively()
        removeFolders(pack.component, except = target)
        return Install.Installed
    }

    /**
     * [component]'s model won't load or run ([reason]): when its files no longer match their
     * pins it is marked [State.Broken] (shown to the user) until downloaded again, which
     * replaces them, or removed. When they do match, the runtime is at fault, the same bytes
     * again would not help, and nothing is marked.
     *
     * @return whether it was marked broken.
     */
    fun markBrokenIfDamaged(component: Component, reason: String): Boolean {
        val dir = folderOf(catalog.packFor(component))
        if (!dir.isDirectory || intact(component)) return false
        File(dir, BROKEN).writeText(reason.take(MAX_REASON))
        return true
    }

    /** Deletes [component]'s model files, any version. Its analysis is the caller's to forget. */
    fun remove(component: Component) = removeFolders(component)

    /**
     * Whether [component]'s installed files still match their pins, read again in full: a
     * model that won't load is then the runtime's trouble, not the files'.
     */
    fun intact(component: Component): Boolean {
        val pack = catalog.packFor(component)
        return pack.models.all { File(folderOf(pack), it.file).let { f -> f.isFile && sha256(f) == it.sha256 } }
    }

    /**
     * Removes what no current pack owns: staging folders an install left as its process
     * died, and folders of packs this release no longer offers (older versions). Call when
     * the engine opens, before any install.
     *
     * @return the components whose installed pack this release superseded: they are Off
     *   until downloaded again, and what was found with the old pack is theirs to forget.
     */
    fun cleanUp(): Set<Component> {
        val current = catalog.packs.map { folderOf(it).name }.toSet()
        val stale = root.listFiles().orEmpty().filter { it.name !in current }
        stale.forEach { it.deleteRecursively() }
        return stale
            .mapNotNull { f -> catalog.packs.firstOrNull { f.name.startsWith("${it.id}-v") }?.component }
            .toSet()
    }

    private fun removeFolders(component: Component, except: File? = null) {
        val ids =
            catalog.packs
                .filter { it.component == component }
                .map { it.id }
                .toSet()
        root
            .listFiles()
            .orEmpty()
            .filter { f -> f != except && !f.name.startsWith(STAGING) && ids.any { f.name.startsWith("$it-v") } }
            .forEach { it.deleteRecursively() }
    }

    private fun folderOf(pack: ModelPack) = File(root, "${pack.id}-v${pack.version}")

    companion object {
        /** Prefix of staging folders: never a pack's, as pack ids start with a letter or digit. */
        private const val STAGING = ".staging-"

        private const val BROKEN = ".broken"

        private const val MAX_REASON = 300

        /** The SHA-256 of [file], as lowercase hex. */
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
