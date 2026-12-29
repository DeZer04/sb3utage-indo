package io.github.dezer04.sb3umodstudio.core

import io.github.dezer04.sb3umodstudio.core.studio.Effects
import io.github.dezer04.sb3umodstudio.core.studio.FxChar
import io.github.dezer04.sb3umodstudio.core.studio.FxForm
import io.github.dezer04.sb3umodstudio.core.studio.ModForm
import io.github.dezer04.sb3umodstudio.core.studio.ModOptions
import io.github.dezer04.sb3umodstudio.core.studio.ModPackage
import io.github.dezer04.sb3umodstudio.core.studio.Studio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** The Efek panel's changes and pictures against the web's (golden "fxedit", "fxpanel"). */
class FxEditTest {
    private val ops = listOf(FxColour(120.0), FxColour(-95.0, sat = 1.5, light = 0.8, alpha = 0.5), FxColour(tint = intArrayOf(255, 59, 48)), FxColour(tint = intArrayOf(58, 123, 255), white = true),
        FxColour(tint = intArrayOf(128, 128, 128), white = true, light = 1.4), FxColour())
    private fun r4(v: Double) = JsMath.round(v * 1e4) / 1e4

    @Test fun oneEffect() {
        val battle by lazy { Arc.parse(Golden.read(Effects.BATTLE)) }; val arcs = HashMap<String, Arc>()
        Golden.check("fxedit") { id ->
            val (p, name) = id.split('|'); val arc = arcs.getOrPut(p) { Arc.parse(Golden.read(p)) }; val d = arc.get(name, ArcTypes.EFL)!!.data
            val L = FxPainter.layersOf(d); val last = L.last().els; val g = FxEdit.groupBits(d); val calls = listOf(1L, 6L, 0xFFFFFFFFL, 0x80000000L)
            fun paint(mask: Long) = FxPainter(listOf(arc, battle)).pieces(d, 520, 300, mask).map { q ->
                val s = q.sprite
                listOf(if (s != null) listOf(s.w, s.h, Golden.sha(s.rgba)) else q.glow!!.let { c -> val a = JsMath.round(c[3]); listOf(JsMath.round(c[0]), JsMath.round(c[1]), JsMath.round(c[2]), JsMath.round(a / 255 * 0.8 * 100) / 100) },
                    r4(q.x), r4(q.y), r4(q.w), r4(q.h), r4(q.angle), r4(q.alpha), if (q.over) "source-over" else "lighter")
            }
            jo("ops" to ops.map { Golden.sha(FxEdit.recolour(d, it)) }, "one" to Golden.sha(FxEdit.recolour(d, ops[0], last)), "layers" to L.map { listOf(it.type, it.tex, it.model, it.rgba, it.sub, it.off, it.els.toList()) },
                "main" to FxPainter.mainColours(d), "bits" to g, "reach" to listOf(FxEdit.sizeReach(d), FxEdit.sizeReach(d, 1)), "layer" to Golden.sha(FxEdit.setLayerColour(d, last, intArrayOf(10, 200, 90))),
                "off" to Golden.sha(FxEdit.setMasks(d, Fx.readEfl(d).els.associate { it.k to 0L })), "hide" to Golden.sha(FxEdit.setMasks(d, last.associateWith { 0L })),
                "fit" to listOf(Golden.sha(FxEdit.fitGroups(d, calls)), Golden.sha(FxEdit.fitGroups(d, calls, if (g.isNotEmpty()) 1L shl g.last() else 1L))), "assets" to FxEdit.assetsFor(d, arc).map { it.key },
                "paint" to paint(FxEdit.ALL), "group" to if (g.size > 1) paint(1L shl g[0]) else null)
        }
    }

    private fun studio() = Studio(FolderGame(Golden.root!!, true))
    @Test fun panel() = Golden.check("fxpanel") { id ->
        val (pl, from, slot) = id.split('|'); val s = studio(); val fx = Effects(s)
        fun list(C: FxChar) = C.list.map { e -> listOf(e.slot, e.path, e.name, e.isNew, e.changed, Golden.sha(e.data), e.recs.map { it.i }, e.uses.map { listOf(it.file, it.idx, it.frame, it.mask) }) }
        fun state() = jo("list" to list(fx.read(pl)), "arcs" to Effects.paths(pl).map { q -> s.edits[q]?.let { Golden.sha(it.build()) } })
        val theirs = fx.read(from); val out = arrayListOf<Any?>(state(), list(theirs))
        fun step(f: (FxChar) -> Unit) { val n = s.history.undo.size; f(fx.read(pl)); assertEquals("one undo step", n + 1, s.history.undo.size); out.add(state()) }
        step { C -> fx.swap(C, C.list[0], theirs, theirs.bySlot(slot.toInt())!!, 0, FxForm(hue = 40)) }
        step { C -> fx.resize(C, C.list[1], 130) }
        step { C -> fx.swap(C, C.list[0], C, C.list[2], 0, FxForm()) }
        step { C -> fx.restore(C, C.list[0]) }
        out
    }

    /** a recoloured character is what the mod's own check lets through; back to the game's files, nothing is left in the mod */
    @Test fun allAndBack() {
        assumeTrue("game files not found (sb3u.files)", Golden.root != null)
        val s = studio(); val fx = Effects(s); val pl = "pl000"
        val common = fx.read(pl).recs.count { it.coll == 0L }
        val (label, more) = fx.recolourAll(fx.read(pl), FxForm("tint", tint = 0x35d06a, alpha = 80))
        assertEquals("Semua efek Date Masamune: warna #35d06a, pekat 80%", label); assertEquals(common > 0, more != null)
        assertEquals(Effects.paths(pl).toSet(), s.edits.keys)
        val C = fx.read(pl); assertEquals(C.list.size, C.changed)
        assertEquals("Efek 000: warna #35d06a, pekat 80%", s.notes.getValue(Effects.paths(pl)[0]).getValue(Studio.key("effect\\efl\\pl\\pl000\\pl000_000", ArcTypes.EFL)))
        val a = s.edits.getValue(Effects.paths(pl)[0]); val b = s.edits.getValue(Effects.paths(pl)[1])
        for (e in C.list) assertTrue(e.name, equalBytes(a.get(e.path, ArcTypes.EFL)!!.data, b.get(e.path, ArcTypes.EFL)!!.data))
        assertEquals(emptyList<String>(), Fx.check(pl, a, emptySet(), orig = s.origArc(Effects.paths(pl)[0])).filter { "slot" in it || "panggilan" in it })
        // off, and on again with the layers the game itself draws
        val e = C.list[0]; fx.turn(C, e, false); val off = fx.read(pl).list.first { it.slot == e.slot }; assertTrue(off.off)
        fx.turn(fx.read(pl), off, true); val on = fx.read(pl).list.first { it.slot == e.slot }; assertFalse(on.off)
        assertEquals(Fx.readEfl(e.data).els.map { it.mask }, Fx.readEfl(on.data).els.map { it.mask })
        // the size it has already is no change
        val even = fx.read(pl).list.first { fx.sizeOf(it) != null }; assertNull(fx.resize(fx.read(pl), even, fx.sizeOf(even)!!))
        for (x in fx.read(pl).list) fx.restore(fx.read(pl), fx.read(pl).list.first { it.slot == x.slot })
        assertTrue(s.edits.keys.toString(), s.edits.isEmpty()); assertTrue(s.notes.isEmpty())
        while (s.history.canUndo) s.history.undo()
        assertFalse(s.hasEdits)
    }

    /** a whole mod with every kind of change, the hardest swap too (models of another character, the effect also in an opponent's file): our check and the web's say the same, and nothing that crashes */
    @Test fun webCheckerAgrees() {
        val repo = System.getProperty("sb3u.repo"); val web = repo?.let { File(it, "tools/modstudio/verify_mod.mjs") }
        assumeTrue("no game, node or checker", Golden.root != null && web != null && web.isFile && try { ProcessBuilder("node", "--version").start().waitFor() == 0 } catch (_: Exception) { false })
        val s = studio(); val fx = Effects(s); val pl = "pl000"; fun now() = fx.read(pl)
        fx.recolourAll(now(), FxForm("tint", tint = 0x35d06a)); val list = now().list.map { it.slot }; fun e(i: Int) = now().bySlot(list[i])!!
        // the effect of another character that brings the most pictures of its own
        val other = fx.read("pl015"); val x = other.list.maxBy { FxEdit.assetsFor(it.data, other.def).size }; assertTrue(FxEdit.assetsFor(x.data, other.def).isNotEmpty())
        val was = s.getArc(Effects.paths(pl)[0]).members.size
        fx.swap(now(), e(0), other, x, 0, FxForm(hue = 60)); assertTrue(s.getArc(Effects.paths(pl)[0]).members.size > was)
        val sized = now().list.first { it.slot != list[0] && it.recs.isNotEmpty() }; fx.resize(now(), sized, 180)
        fx.turn(now(), e(3), false); FxPainter.layersOf(e(4).data).let { l -> fx.showLayer(now(), e(4), l[0], false) }; FxPainter.layersOf(e(5).data).let { l -> fx.layerColour(now(), e(5), l[0], 0xff2010) }
        val c = ModPackage.make(s, ModForm("efek-uji", "Efek uji", "1.0", "uji", "Efek satu karakter, dibuat oleh tes."), ModOptions(), null)
        val f = File(repo, "out/packages").apply { mkdirs() }.let { File(it, "efek-uji-1.0.sb3umod") }; f.writeBytes(c.pkg.bytes)
        println(c.notes); assertEquals(Json.stringify(c.verify!!.toJson()["findings"]), listOf("BESAR"), (c.verify!!.toJson()["findings"] as List<*>).map { (Json.parse(Json.stringify(it)) as Map<*, *>)["code"] })
        val run = ProcessBuilder("node", web!!.path, Golden.root!!.path, f.path, "--json").redirectErrorStream(false).start()
        val text = String(run.inputStream.readBytes(), Charsets.UTF_8); val code = run.waitFor()
        @Suppress("UNCHECKED_CAST") val res = Json.parse(text) as Map<String, Any?>
        println("verify_mod.mjs: exit $code, verdict ${res["verdict"]}, ${(res["findings"] as? List<*>)?.size} findings, ${c.pkg.bytes.size} B")
        assertEquals("risk", c.level); assertEquals(1, code); assertEquals(c.verify!!.verdict, res["verdict"]); assertEquals(Json.stringify(c.verify!!.toJson()["findings"]), Json.stringify(res["findings"]))
    }
}
