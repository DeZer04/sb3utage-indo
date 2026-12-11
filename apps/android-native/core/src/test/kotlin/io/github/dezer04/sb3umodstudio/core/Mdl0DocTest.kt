package io.github.dezer04.sb3umodstudio.core

import org.junit.Test

class Mdl0DocTest {
    private var cached: Pair<String, Arc>? = null
    private fun arc(p: String): Arc = cached?.takeIf { it.first == p }?.second ?: Arc.parse(Golden.read(p)).also { cached = p to it }

    @Test fun roundTrip() = Golden.check("mdl0doc") { id ->
        val (p, name) = id.split('|')
        val d = arc(p).get(name, ArcTypes.RMD)!!.data
        try {
            val doc = Mdl0Docs.readModel(d)
            val w = Mdl0Docs.writeModel(doc); val sp = Mdl0Docs.writeModel(doc, spread = 8)
            jo("same" to w.contentEquals(d), "w" to Golden.sha(w), "spread" to Golden.sha(sp), "order" to doc.order, "texPaths" to doc.texPaths, "mtx" to doc.mtx.size,
                "counts" to listOf(doc.defs.size, doc.bones.size) + Mdl0Docs.ARRAYS.map { doc.arrays.getValue(it).size } +
                    listOf(doc.materials.size, doc.shaders.size, doc.shaderNames.size, doc.objects.size, doc.textures.size, doc.palettes.size),
                "links" to doc.textures.map { t -> listOf(t.name, t.refs.map { it.toList() }) })
        } catch (e: IllegalArgumentException) { jo("error" to e.message) }
    }
}
