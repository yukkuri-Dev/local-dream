package io.github.xororz.localdream.service

import io.github.xororz.localdream.data.DitEngine
import io.github.xororz.localdream.data.SharedFiles
import java.io.File
import java.io.IOException

/** One file of a package: its address, its place, and its published size, or -1 if the server does not say. */
internal class PackagePart(val url: String, val dest: File, val size: Long) {
    // A DiT that was packed here is complete too, although it is smaller than the published file.
    val isComplete: Boolean get() = size > 0 && (dest.length() == size || DitEngine.isPacked(dest))

    // Many packages use the same name for different files, so the address has to be the same too.
    fun findIn(others: Map<String, List<File>>): File? = others[url]?.firstOrNull { size > 0 && it.length() == size }
}

/**
 * Brings the [parts] of a package that are missing into the folder of its model.
 *
 * What another model already has is used again instead of downloaded: [others] are the files of the
 * other models by address. Where the storage has no links it is copied. [fetch] writes a part to the
 * given file, from the given file of another model or else from its address; the last argument is the
 * number of bytes of the package that are complete before it.
 */
internal suspend fun completePackage(
    parts: List<PackagePart>,
    others: Map<String, List<File>>,
    log: (String) -> Unit = {},
    fetch: suspend (part: PackagePart, from: File?, to: File, completedBytes: Long) -> Unit,
) {
    val links = mutableListOf<File>()
    var finished = false
    try {
        for (part in parts) {
            if (part.isComplete) {
                log("Package file already complete: ${part.dest.name}")
                continue
            }
            val other = part.findIn(others) ?: continue
            if (SharedFiles.link(other, part.dest)) {
                links += part.dest
                log("Package file ${part.dest.name} linked to ${other.path}")
            }
        }

        val (complete, missing) = parts.partition { it.isComplete }
        var completedBytes = complete.sumOf { it.size }
        for (part in missing) {
            val temp = File("${part.dest.path}.part")
            val other = part.findIn(others)?.takeIf { (temp.parentFile?.usableSpace ?: 0L) >= part.size }
            val copied = other != null && try {
                log("Copying package file ${part.dest.name} from ${other.path}")
                fetch(part, other, temp, completedBytes)
                temp.length() == part.size
            } catch (e: IOException) {
                log("Could not copy it, downloading: $e")
                false
            }
            if (!copied) fetch(part, null, temp, completedBytes)
            if (part.dest.exists()) part.dest.delete()
            if (!temp.renameTo(part.dest)) throw IOException("Failed to install ${part.dest.name}")
            completedBytes += if (part.size > 0) part.size else part.dest.length()
        }
        finished = true
    } finally {
        // The next attempt makes them again at no cost. Left in a folder that is not listed as a model,
        // one would keep the file when the model it belongs to is deleted.
        if (!finished) links.filter(SharedFiles::isLink).forEach { it.delete() }
    }
}
