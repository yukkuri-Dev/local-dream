package io.github.xororz.localdream.data

import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Files that several models have in common, such as the text encoder of two video models.
 *
 * In app storage only one model holds the file, and the folders of the others have a symbolic
 * link to it. Android does not let apps make hard links, so the file has to be passed on when
 * the model that holds it goes: files of models are deleted with [delete] and [deleteFolder].
 * Shared storage has no links of either kind; every model there has its own copy.
 */
object SharedFiles {
    // Deleting a model and linking to its files must not overlap.
    private val lock = Any()

    /** The files of [models] that are on the device, by the address they are downloaded from. */
    fun byAddress(models: List<Model>, modelsDir: File): Map<String, List<File>> = models
        .filterNot { VideoModel.conflictsWithImport(File(modelsDir, it.id)) }
        .flatMap { model ->
            model.packageFiles.map { entry ->
                val (remote, local) = Model.packageEntry(entry)
                "${model.baseUrl.removeSuffix("/")}/$remote" to File(File(modelsDir, model.id), local)
            }
        }
        .filter { (_, file) -> file.isFile }
        .groupBy({ it.first }, { it.second })

    fun isLink(file: File): Boolean = Files.isSymbolicLink(file.toPath())

    /**
     * Makes [dest] a link to [source], a file in the folder of another model.
     * Returns false, without [dest], where the storage has no links.
     */
    fun link(source: File, dest: File): Boolean = synchronized(lock) {
        try {
            // Never a link to a link: only the file itself is passed on.
            val file = source.canonicalFile
            val linked = file.isFile && file != dest.canonicalFile &&
                file.parentFile?.parentFile == dest.parentFile?.canonicalFile?.parentFile
            if (linked) point(dest, file)
            linked
        } catch (_: IOException) {
            false
        }
    }

    /** Other models that link to [file]. */
    fun linksTo(file: File): List<File> {
        if (!file.isFile || isLink(file)) return emptyList()
        return file.parentFile?.parentFile?.listFiles().orEmpty()
            .filter { it.isDirectory }
            .flatMap { it.listFiles().orEmpty().asList() }
            .filter { isLink(it) && it.exists() && Files.isSameFile(it.toPath(), file.toPath()) }
    }

    /** Deletes [file] from its folder. If other models link to it, one of them holds it from then on. */
    fun delete(file: File): Boolean = synchronized(lock) {
        try {
            val links = linksTo(file)
            val heir = links.firstOrNull() ?: return file.delete()
            // Until the last step these lead to the file over the link of the heir, so no model is
            // without its file at any point.
            links.drop(1).forEach { point(it, heir) }
            file.renameTo(heir)
        } catch (_: IOException) {
            false
        }
    }

    /** Deletes the [folder] of a model, but not the files other models still need. */
    fun deleteFolder(folder: File): Boolean = synchronized(lock) {
        folder.listFiles().orEmpty().filter { it.isFile }.all(::delete) && folder.deleteRecursively()
    }

    // Replaces whatever is at [link] in one step. Relative, so it stays right wherever the models are.
    private fun point(link: File, file: File) {
        val temp = File(link.path + ".part")
        Files.deleteIfExists(temp.toPath())
        Files.createSymbolicLink(temp.toPath(), File("../${file.parentFile?.name}/${file.name}").toPath())
        if (!temp.renameTo(link)) {
            temp.delete()
            throw IOException("could not link ${link.path}")
        }
    }
}
