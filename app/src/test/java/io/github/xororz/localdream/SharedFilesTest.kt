package io.github.xororz.localdream

import io.github.xororz.localdream.data.Model
import io.github.xororz.localdream.data.ModelStorage
import io.github.xororz.localdream.data.SharedFiles
import io.github.xororz.localdream.data.VideoModel
import io.github.xororz.localdream.service.PackagePart
import io.github.xororz.localdream.service.completePackage
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedFilesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val modelsDir by lazy { tmp.newFolder("models") }

    private fun file(name: String) = File(modelsDir, name).apply { parentFile?.mkdirs() }

    private fun write(name: String, text: String) = file(name).apply { writeText(text) }

    private fun links(name: String, to: String) = file(name).also { assertTrue(SharedFiles.link(file(to), it)) }

    private fun model(id: String, vararg files: String, baseUrl: String = "https://hub/") = Model(
        id = id,
        name = id,
        description = "",
        baseUrl = baseUrl,
        packageFiles = files.toList(),
    )

    /** What a package asks for: the name and the source of each part, and the bytes before it. */
    private fun complete(
        parts: List<PackagePart>,
        others: Map<String, List<File>>,
        content: (PackagePart, File?) -> String,
    ): List<Triple<String, File?, Long>> {
        val fetched = mutableListOf<Triple<String, File?, Long>>()
        runBlocking {
            completePackage(parts, others) { part, from, to, completed ->
                fetched += Triple(part.dest.name, from, completed)
                to.writeText(content(part, from))
            }
        }
        return fetched
    }

    @Test
    fun theOtherModelKeepsTheFileWhenOneIsDeleted() {
        for (deleted in listOf("a", "b")) {
            write("a/llm.gguf", "text encoder")
            links("b/llm.gguf", to = "a/llm.gguf")
            write("$deleted/dit.safetensors", "own")

            assertTrue(SharedFiles.deleteFolder(file(deleted)))

            val left = file(if (deleted == "a") "b/llm.gguf" else "a/llm.gguf")
            assertEquals("text encoder", left.readText())
            assertFalse(SharedFiles.isLink(left))
            assertEquals(listOf(left.parentFile), modelsDir.listFiles()?.toList())
            assertTrue(SharedFiles.deleteFolder(left.parentFile!!))
        }
        assertEquals(0, modelsDir.list()?.size)
    }

    @Test
    fun oneOfSeveralModelsInheritsTheFile() {
        write("a/vae.safetensors", "vae")
        val others = listOf("b", "c", "d").map { links("$it/vae.safetensors", to = "a/vae.safetensors") }

        assertTrue(SharedFiles.delete(file("a/vae.safetensors")))

        assertFalse(file("a/vae.safetensors").exists())
        others.forEach { assertEquals("vae", it.readText()) }
        assertEquals(1, others.count { !SharedFiles.isLink(it) })
        assertEquals(others.map { it.name }, others.flatMap { it.parentFile?.list().orEmpty().toList() })

        // Down to the last one.
        others.forEach { model ->
            assertTrue(SharedFiles.deleteFolder(model.parentFile!!))
            others.filter { it.parentFile!!.exists() }.forEach { assertEquals("vae", it.readText()) }
        }
        assertEquals(listOf("a"), modelsDir.list()?.toList())
    }

    @Test
    fun linksLeadToTheFileItself() {
        write("a/llm.gguf", "text encoder")
        links("b/llm.gguf", to = "a/llm.gguf")
        val third = links("c/llm.gguf", to = "b/llm.gguf")

        assertTrue(SharedFiles.deleteFolder(file("b")))

        assertEquals("text encoder", third.readText())
        // Nothing to link to: the file is gone, the same one, or not in the folder of a model.
        assertFalse(SharedFiles.link(file("b/llm.gguf"), third))
        assertFalse(SharedFiles.link(third, file("a/llm.gguf")))
        assertFalse(SharedFiles.link(File(tmp.root, "llm.gguf").apply { createNewFile() }, third))
        assertEquals("text encoder", third.readText())
        assertEquals("text encoder", file("a/llm.gguf").readText())
    }

    @Test
    fun replacingAFileDoesNotChangeTheOtherModel() {
        // What downloading again and packing the weights do: a new file takes the place of the old one.
        write("a/llm.gguf", "old")
        val link = links("b/llm.gguf", to = "a/llm.gguf")
        assertTrue(write("b/llm.gguf.packing", "packed").renameTo(link))

        assertEquals("packed", link.readText())
        assertEquals("old", file("a/llm.gguf").readText())
    }

    @Test
    fun filesAreFoundByAddressNotByName() {
        val a = write("a/llm.gguf", "1234")
        write("b/llm.gguf", "5678")
        write("c/llm.gguf", "1234")
        val models = listOf(
            model("a", "one/model.gguf|llm.gguf", "one/vae.safetensors"),
            model("b", "two/model.gguf|llm.gguf"),
            model("c", "one/model.gguf|llm.gguf", baseUrl = "https://elsewhere/"),
        )
        val others = SharedFiles.byAddress(models, modelsDir)

        assertEquals(listOf(a), others["https://hub/one/model.gguf"])
        // Not on the device.
        assertNull(others["https://hub/one/vae.safetensors"])

        fun find(url: String, size: Long) = PackagePart(url, file("d/llm.gguf"), size).findIn(others)
        assertEquals(a, find("https://hub/one/model.gguf", 4))
        assertNull(find("https://hub/one/model.gguf", 5))
        assertNull(find("https://hub/one/model.gguf", -1))
        assertNull(find("https://hub/three/model.gguf", 4))
    }

    @Test
    fun importsAreNoSourceOfFiles() {
        val id = VideoModel.FASTWAN.id
        write("$id/llm.gguf", "imported")
        val models = listOf(model(id, "one/model.gguf|llm.gguf"))
        assertEquals(1, SharedFiles.byAddress(models, modelsDir).size)
        file("$id/KLEIN").createNewFile()
        assertEquals(0, SharedFiles.byAddress(models, modelsDir).size)
    }

    @Test
    fun onlyMissingFilesAreDownloaded() {
        val llm = write("a/llm.gguf", "text encoder")
        val parts = listOf(
            PackagePart("dit", file("b/dit.safetensors"), 3),
            PackagePart("llm", file("b/llm.gguf"), 12),
            PackagePart("tokenizer", write("b/tokenizer.json", "{}"), 2),
            PackagePart("vae", file("b/vae.safetensors"), -1),
        )

        val fetched = complete(parts, mapOf("llm" to listOf(llm), "vae" to listOf(llm))) { part, _ -> part.url }

        // The progress goes on from what is there already.
        assertEquals(listOf(Triple("dit.safetensors", null, 14L), Triple("vae.safetensors", null, 17L)), fetched)
        assertEquals("text encoder", file("b/llm.gguf").readText())
        assertTrue(SharedFiles.isLink(file("b/llm.gguf")))
        assertEquals("vae", file("b/vae.safetensors").readText())
        assertEquals(4, file("b").list()?.size)
    }

    @Test
    fun aFailedDownloadLeavesNoLinks() {
        val llm = write("a/llm.gguf", "text encoder")
        val parts = listOf(
            PackagePart("dit", file("b/dit.safetensors"), 3),
            PackagePart("llm", file("b/llm.gguf"), 12),
        )
        assertThrows(IllegalStateException::class.java) {
            complete(parts, mapOf("llm" to listOf(llm))) { _, _ -> error("403") }
        }
        assertEquals(0, file("b").list()?.size)
        assertEquals("text encoder", llm.readText())

        // The other model was deleted meanwhile: this is the only copy now.
        assertThrows(IllegalStateException::class.java) {
            complete(parts, mapOf("llm" to listOf(llm))) { _, _ ->
                assertTrue(SharedFiles.deleteFolder(file("a")))
                error("403")
            }
        }
        assertEquals("text encoder", file("b/llm.gguf").readText())
    }

    @Test
    fun withoutLinksTheFileIsCopiedOrElseDownloaded() {
        // A file that is not in the folder of another model is never linked to, just like on shared storage.
        val llm = File(tmp.root, "llm.gguf").apply { writeText("text encoder") }
        val parts = listOf(
            PackagePart("dit", file("b/dit.safetensors"), 3),
            PackagePart("llm", file("b/llm.gguf"), 12),
        )
        val others = mapOf("llm" to listOf(llm))

        val fetched = complete(parts, others) { part, from -> from?.readText() ?: part.url }
        assertEquals(listOf(Triple("dit.safetensors", null, 0L), Triple("llm.gguf", llm, 3L)), fetched)
        assertEquals("text encoder", file("b/llm.gguf").readText())
        assertFalse(SharedFiles.isLink(file("b/llm.gguf")))

        for (failure in listOf("short copy", "no copy")) {
            file("b/llm.gguf").delete()
            complete(parts, others) { _, from ->
                when {
                    from == null -> "from the net"
                    failure == "no copy" -> throw IOException(failure)
                    else -> "short"
                }
            }
            assertEquals("from the net", file("b/llm.gguf").readText())
            assertEquals(2, file("b").list()?.size)
        }
    }

    @Test
    fun movingToSharedStorageGivesEachModelItsFile() {
        // Whatever folder comes first, and also if the move is interrupted.
        for (holder in listOf("a", "b", "c")) {
            for (stopAfter in 0..3) {
                val names = listOf("a", "b", "c")
                write("$holder/vae.safetensors", "the vae")
                names.filter { it != holder }.forEach { links("$it/vae.safetensors", to = "$holder/vae.safetensors") }
                val dst = File(tmp.root, "shared/models")
                val journal = ModelStorage.MoveJournal(File(tmp.root, "journal"))

                var copied = 0L
                val move = { limit: Long ->
                    ModelStorage.moveTree(modelsDir, dst, journal, rename = { _, _ -> false }) {
                        copied += it
                        if (copied > limit) throw IOException("stopped")
                    }
                }
                if (stopAfter < 3) assertThrows(IOException::class.java) { move(stopAfter * 7L) }
                names.forEach { name ->
                    val places = listOf(file("$name/vae.safetensors"), File(dst, "$name/vae.safetensors"))
                    assertEquals("the vae", places.first { it.exists() }.readText())
                }
                move(Long.MAX_VALUE)

                assertFalse(modelsDir.exists())
                names.forEach { name ->
                    val moved = File(dst, "$name/vae.safetensors")
                    assertEquals("the vae", moved.readText())
                    assertFalse(SharedFiles.isLink(moved))
                }
                assertTrue(File(tmp.root, "shared").deleteRecursively())
            }
        }
    }

    @Test
    fun aFileIsPassedOnWhenAMoveIsResumed() {
        // The app died after the copy was complete, before the file was deleted.
        val from = write("a/vae.safetensors", "the vae")
        links("b/vae.safetensors", to = "a/vae.safetensors")
        val dst = File(tmp.root, "dst")
        val copy = File(dst, "a/vae.safetensors").apply { parentFile?.mkdirs() }.apply { writeText("the vae") }
        val journal = ModelStorage.MoveJournal(File(tmp.root, "journal"))
        journal.record(from, copy)

        ModelStorage.moveTree(modelsDir, dst, journal, rename = { _, _ -> false }) {}

        listOf("a", "b").forEach { assertEquals("the vae", File(dst, "$it/vae.safetensors").readText()) }
        assertFalse(modelsDir.exists())
    }

    @Test
    fun aLinkThatLeadsNowhereDoesNotStopAMove() {
        val vae = write("a/vae.safetensors", "vae")
        links("b/vae.safetensors", to = "a/vae.safetensors")
        assertTrue(vae.delete())
        val dst = File(tmp.root, "dst")

        ModelStorage.moveTree(
            modelsDir,
            dst,
            ModelStorage.MoveJournal(File(tmp.root, "journal")),
            rename = { _, _ -> false },
        ) {}

        assertEquals(listOf("a", "b"), dst.list()?.sorted())
        assertEquals(0, File(dst, "b").list()?.size)
        assertFalse(modelsDir.exists())
    }
}
