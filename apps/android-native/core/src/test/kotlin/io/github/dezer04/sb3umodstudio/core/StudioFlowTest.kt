package io.github.dezer04.sb3umodstudio.core

import io.github.dezer04.sb3umodstudio.core.studio.CharTex
import io.github.dezer04.sb3umodstudio.core.studio.ModForm
import io.github.dezer04.sb3umodstudio.core.studio.ModOptions
import io.github.dezer04.sb3umodstudio.core.studio.ModPackage
import io.github.dezer04.sb3umodstudio.core.studio.Recolour
import io.github.dezer04.sb3umodstudio.core.studio.Region
import io.github.dezer04.sb3umodstudio.core.studio.Studio
import io.github.dezer04.sb3umodstudio.core.studio.TexRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The app's edit -> export path (the code the screens call) against the web studio's: a character texture recoloured
 * as a whole and a weapon swap give the same .sb3umod bytes, the same re-applied files and Riivolution zip, and the HD
 * pack the same Dolphin names and pictures (golden "studioflow", made by make_golden.mjs the way studio.js does it).
 */
class StudioFlowTest {
    private class Flow(val s: Studio, val mp: String, val tex: String, val c: io.github.dezer04.sb3umodstudio.core.studio.Checked, val riiv: ByteArray)

    private val flow: Flow by lazy {
        val s = Studio(FolderGame(Golden.root!!, original0 = true))
        val mp = "nativeWii/rom/player/pl000/pl000_model.arc"
        val tm = s.getArc(mp).members.first { it.type == ArcTypes.TEX && !Fmt.isPalette(Tex.parse(it.data).fmt) }
        val T = CharTex.select(s, TexRef(tm.short, tm.name, mp))
        CharTex.applyRecolour(s, T, Recolour(40, 120, 90), Region.ALL)
        fun P(n: String) = "nativeWii/rom/player/pl008/pl008_$n.arc"
        val plan = CharTex.swapPlan(s, "pl008", P("wep00"), P("wep01"))
        assertTrue(plan.errors.toString(), CharTex.applySwap(s, P("wep00"), P("wep01"), plan) != null)
        val c = ModPackage.make(s, ModForm("studio-flow", "Studio flow", "1.0", "test", "uji", "CC BY 4.0"), ModOptions(), null)
        Flow(s, mp, tm.name, c, ModPackage.riivolution(s, c).first)
    }

    @Test fun matchesWebStudio() = Golden.check("studioflow") { id ->
        val f = flow
        if (id == "package") {
            jo("texture" to listOf(f.mp, f.tex), "notes" to f.s.notes.map { (p, m) -> listOf(p, m.map { (k, v) -> listOf(k, v) }) },
                "bytes" to Golden.sha(f.c.pkg.bytes), "len" to f.c.pkg.bytes.size, "manifest" to f.c.pkg.manifest, "copies" to f.c.pkg.copies,
                "applied" to f.c.check.files.map { (p, d) -> listOf(p, Golden.sha(d)) }, "refused" to f.c.check.refused.map { listOf(it.first, it.second) },
                "riiv" to Golden.sha(f.riiv))
        } else {
            val pack = ModPackage.hdTextures(f.s, both = false, mips = true)
            pack.files.keys.filter { !it.contains("_mip") }.map { k ->
                val name = k.removeSuffix(".png"); val img = Gltf.decodePng(pack.files.getValue(k))
                val mips = generateSequence(1) { it + 1 }.map { pack.files["${name}_mip$it.png"] }.takeWhile { it != null }
                    .map { Gltf.decodePng(it!!).let { L -> listOf(L.w, L.h, Golden.sha(L.rgba)) } }.toList()
                listOf(name, img.w, img.h, Golden.sha(img.rgba), mips)
            }
        }
    }

    /** undo / redo / goto over the same edits, and the change list's rows (history.js) */
    @Test fun historyAndChanges() {
        assumeTrue(Golden.root != null)
        val s = Studio(FolderGame(Golden.root!!, original0 = true))
        val mp = "nativeWii/rom/player/pl000/pl000_model.arc"
        val tm = s.getArc(mp).members.first { it.type == ArcTypes.TEX && !Fmt.isPalette(Tex.parse(it.data).fmt) }
        val T = CharTex.select(s, TexRef(tm.short, tm.name, mp))
        CharTex.applyRecolour(s, T, Recolour(40, 120, 90), Region.ALL)
        assertEquals(1, s.history.undo.size)
        assertEquals(listOf("pl000_model.arc"), s.changeRows().map { it.file })
        assertEquals("pl000_body_BM: warna: hue 40°, sat 120%, terang 90%", s.changeRows()[0].rows[0].note)
        s.history.undo()
        assertTrue(s.edits.isEmpty() && s.hd.isEmpty())
        s.history.redo()
        assertEquals(setOf(mp), s.edits.keys)
        // back to the original bytes: the file drops out of the mod (pruneEdits)
        CharTex.revert(s, CharTex.select(s, TexRef(tm.short, tm.name, mp)))
        assertFalse(s.edits.containsKey(mp))
        assertEquals(2, s.history.undo.size)          // the recolour (undone, redone) and the revert
        s.history.goto(1)
        assertEquals(setOf(mp), s.edits.keys)
        assertEquals(listOf("Awal (game asli)"), s.history.items().filter { it.n == 0 }.map { it.label })
        // reverting the file from the change list
        s.revertChange(mp, null)
        assertTrue(s.changeRows().isEmpty())
    }
}
