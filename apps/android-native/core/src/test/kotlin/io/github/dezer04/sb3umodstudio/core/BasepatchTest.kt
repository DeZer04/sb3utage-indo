package io.github.dezer04.sb3umodstudio.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class BasepatchTest {
    private val patch = File(System.getenv("SB3U_PATCH") ?: "D:/basara_scratch/release_patches/SB3U-INDO-Full-v1.3.2.patch")

    @Suppress("UNCHECKED_CAST")
    @Test fun translationPatch() {
        assumeTrue("no .patch at $patch", patch.isFile)
        val game by lazy { FolderGame(Golden.root!!) }
        Golden.check("basepatch") { id ->
            if (id == "header") {
                val h = patch.inputStream().use { Basepatch.readHeader(it) }
                return@check jo("file" to patch.name, "format" to h["format"], "game" to h["game"], "id" to h["id"], "version" to h["version"], "files" to h["files"])
            }
            val needed = (Json.parse(Golden.cases("basepatch").first { it.id == id }.json) as Map<String, Any?>)["needed"] as List<String>
            val got = patch.inputStream().use { Basepatch.readTranslationPatch(it, needed, game) }
            jo("needed" to needed, "got" to got.map { (p, d) -> listOf(p, d.size, Golden.sha(d)) })
        }
    }
}
