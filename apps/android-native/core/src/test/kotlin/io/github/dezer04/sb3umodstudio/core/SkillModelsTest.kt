package io.github.dezer04.sb3umodstudio.core

import io.github.dezer04.sb3umodstudio.core.studio.CharTex
import io.github.dezer04.sb3umodstudio.core.studio.Chars
import io.github.dezer04.sb3umodstudio.core.studio.ModForm
import io.github.dezer04.sb3umodstudio.core.studio.ModOptions
import io.github.dezer04.sb3umodstudio.core.studio.ModPackage
import io.github.dezer04.sb3umodstudio.core.studio.Model3d
import io.github.dezer04.sb3umodstudio.core.studio.Recolour
import io.github.dezer04.sb3umodstudio.core.studio.Region
import io.github.dezer04.sb3umodstudio.core.studio.SkillModels
import io.github.dezer04.sb3umodstudio.core.studio.Studio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * "Model jurus" and the changes that reach every copy of a model, through the code the screens call: the lists, names and
 * motions of all characters and whole mods against the web's modules (golden "skillflow"), what follow() may write, the
 * character a model belongs to, and mods made by the web studio in a real browser, byte for byte.
 */
class SkillModelsTest {
    private val HAWK = "model\\game\\pl024\\wp024_09"; private val BOAR = "model\\game\\pl024\\wp024_10"; private val BEAR = "model\\game\\pl024\\wp024_07"
    private fun P(n: String) = "nativeWii/rom/player/pl024/pl024$n.arc"
    private fun studio() = Studio(FolderGame(Golden.root!!, original0 = true))
    private val out = File(System.getProperty("sb3u.repo") ?: ".", "out/packages")

    private fun recolour(s: Studio, path: String, rmd: String, deg: Int) {
        val om = Chars.open(s, path, rmd, null, 512)
        CharTex.applyRecolour(s, CharTex.select(s, om.refs[0]), Recolour(deg), Region.ALL)
    }
    /** Pisahkan bagian: the first part of the hawk that uses its picture */
    private fun split(s: Studio, size: Int) {
        val om = Chars.open(s, P("_ab"), HAWK, null, 512); val T = CharTex.select(s, om.refs[0]); T.pickDraw = om.drawsUsing(om.refs[0].name).first().index
        CharTex.split(s, om, T, Region.MAT, size, false)
    }
    /** pl024.arc changed for another reason: the last byte of a motion file */
    private fun motion(s: Studio) {
        val m = s.getArc(P("")).members.first { it.type == ArcTypes.LMT && it.short == "pl024_ab" }; val d = m.data.copyOf(); d[d.size - 1] = (d[d.size - 1].toInt() xor 1).toByte()
        s.setMember(P(""), m.name, ArcTypes.LMT, d, "gerak")
    }
    /** Kembalikan of one row in Perubahan */
    private fun revert(s: Studio, path: String, member: String) = s.revertChange(path, s.changeRows().first { it.path == path }.rows.first { it.name == member })
    private class Made(val s: Studio, val json: Any?, val bytes: ByteArray)
    private fun make(s: Studio, f: ModForm, preview: ByteArray? = null): Made {
        val c = ModPackage.make(s, f, ModOptions(preview = preview), null); val v = c.verify!!
        out.mkdirs(); File(out, ModPackage.fileName(c)).writeBytes(c.pkg.bytes)
        return Made(s, jo("notes" to s.notes.map { (p, m) -> listOf(p, m.map { (k, n) -> listOf(k, n) }) }, "bytes" to Golden.sha(c.pkg.bytes), "len" to c.pkg.bytes.size, "manifest" to c.pkg.manifest,
            "copies" to c.pkg.copies, "files" to c.check.files.map { (p, d) -> listOf(p, Golden.sha(d)) }, "refused" to c.check.refused.map { listOf(it.first, it.second) },
            "verdict" to v.verdict, "findings" to v.findings.map { listOf(it.level, it.code, it.where, it.text) }), c.pkg.bytes)
    }
    private fun form(id: String, version: String) = ModForm(id, "Jurus uji", version, "uji", "uji")
    private fun opened(b: ByteArray) = studio().also { ModPackage.open(it, b) }

    private val mods: Map<String, Any?> by lazy {
        val out = LinkedHashMap<String, Any?>()
        fun keep(s: Studio, id: String, v: String): ByteArray { val m = make(s, form(id, v)); out["mod|$id|$v"] = m.json; return m.bytes }
        var s = studio()
        recolour(s, P("_ab"), HAWK, 120); Model3d.hidePart(s, P("_b"), BOAR, Chars.open(s, P("_b"), BOAR, null, 512).model.objects[0].name)
        s = opened(keep(s, "jurus-uji", "1.1"))
        recolour(s, P("_ab"), HAWK, -60); revert(s, P("_b"), BOAR)
        s = opened(keep(s, "jurus-uji", "1.2"))
        split(s, 128)
        keep(s, "jurus-uji", "1.3")
        revert(s, P("_ab"), HAWK + "_BM")
        keep(s, "jurus-uji", "1.4")
        s = studio()
        motion(s)
        recolour(s, P("_zab0"), BEAR, 90); recolour(s, P("_ab"), HAWK, 45)
        keep(s, "jurus-gerak", "1.0")
        out
    }
    private val lists by lazy { studio() }

    @Test fun matchesWeb() = Golden.check("skillflow") { id ->
        if (id.startsWith("mod|")) return@check mods.getValue(id)
        val pl = id.substringAfter('|'); val gs = Chars.groups(lists, pl); val g = gs.lastOrNull { it.title == SkillModels.TITLE }
        jo("title" to SkillModels.TITLE, "named" to gs.filter { it !== g }.flatMap { it.models }.filter { it.plain != null }.map { listOf(it.path, it.rmd, it.plain) },
            "models" to (g?.models ?: emptyList()).map { m ->
                listOf(m.path, m.rmd, m.plain ?: "", Chars.motions(lists, "pl000", m.path, m.rmd, Rmd.parse(lists.getArc(m.path).get(m.rmd, ArcTypes.RMD)!!.data)).map { x ->
                    assertTrue(x.motions.all { (r, t) -> t == "Gerakan ${r.index}" }); listOf(x.name, x.motions.map { it.first.index }) })
            })
    }

    /** 21 names, the group last, every one of its models with a name and all of its pictures, nothing offered twice */
    @Test fun lists() {
        assumeTrue(Golden.root != null)
        val s = lists; val count = LinkedHashMap<String, Int>(); val names = ArrayList<String>()
        for (c in Chars.list(s)) {
            val gs = Chars.groups(s, c.pl); val all = gs.flatMap { it.models }
            assertEquals(c.pl, all.size, all.map { it.path + it.rmd }.toSet().size)
            names += all.mapNotNull { it.plain }
            val g = gs.firstOrNull { it.title == SkillModels.TITLE } ?: continue
            assertTrue(g === gs.last()); count[c.pl] = g.models.size
            for (m in g.models) {
                assertTrue(m.rmd, m.plain != null)
                val om = Chars.open(s, m.path, m.rmd, "pl000", 512)
                assertTrue(m.rmd, om.refs.isNotEmpty() && om.refs.all { it.path != null && "/${c.pl}/" in it.path!! })
            }
        }
        assertEquals("{pl003=1, pl006=2, pl009=2, pl014=1, pl017=4, pl024=7, pl025=1, pl026=1, pl029=1}", count.toString())
        assertEquals(21, names.size); assertEquals("Serigala", Chars.groups(s, "pl024").first { it.title == "Senjata bawaan" }.models.first { it.label == "wp024_08" }.plain)
    }

    /** a model opened while another character's list is the open one: its own pictures, motions and weapons */
    @Test fun ownCharacter() {
        assumeTrue(Golden.root != null)
        val s = lists; val p = "nativeWii/rom/player/pl017/pl017_model.arc"; val rmd = "model\\game\\pl017\\pl017"
        assertEquals("pl017", Chars.charOf(p)); assertNull(Chars.charOf("nativeWii/rom/enemy/m001.arc"))
        assertEquals("pl016", Chars.charOf("nativeWii/roster/azai/azai/rom/player/pl016/pl016_model.arc"))
        fun all(char: String?): String {
            val om = Chars.open(s, p, rmd, char, 512); val (w, first) = Chars.weaponChoices(s, char, p, om.model); val sets = Chars.motions(s, char, p, rmd, om.model)
            assertTrue(om.refs.all { it.path != null && "/pl017/" in it.path!! }); assertTrue(sets.isNotEmpty() && sets.all { "/pl017/" in it.path }); assertTrue(w.isNotEmpty() && w.all { "/pl017/" in it.value })
            return listOf(om.refs.map { it.path }, w.map { it.value }, first, sets.map { it.path + it.name + it.label }, Chars.weaponsInHand(s, first, om.model, char, 512).info).toString()
        }
        assertEquals(all("pl017"), all("pl000")); assertEquals(all("pl017"), all(null))
    }

    // ---- what a change may write (tools/modstudio/test_follow.mjs)
    private val F = listOf("nativeWii/rom/player/pl000/pl000.arc", "nativeWii/rom/enemy/m000.arc", "nativeWii/rom/player/pl000/pl000_wep00.arc", "nativeWii/roster/azai/azai/rom/player/pl016/pl016.arc",
        "nativeWii/roster/azai/azai/rom/player/pl016/pl016_model.arc", "nativeWii/roster/azai/lain/rom/player/pl016/pl016.arc", "nativeWii/roster/hanbei/azai/rom/player/pl016/pl016.arc")
    private val none = object : Game() { override val kind = "test"; override val label = "uji"; override fun readRaw(path: String): ByteArray? = null }
    private fun arc(first: Int) = Arc(7, arrayListOf(Member("m", ArcTypes.RMD, 2, byteArrayOf(first.toByte(), 1)), Member("t", ArcTypes.TEX, 2, byteArrayOf(5))))
    private fun mod(own: Map<Int, Int> = emptyMap()) = Studio(none).also { s -> F.forEachIndexed { i, p -> s.edits[p] = arc(own[i] ?: 7) } }
    private fun change(at: Int, own: Map<Int, Int> = emptyMap()): Pair<Studio, List<Int>> {
        val s = mod(own); val a = s.edits.getValue(F[at]); val was = a.snapshot()
        a.members[0].setData(byteArrayOf(9, 9)); a.members.add(Member("baru", ArcTypes.TEX, 2, byteArrayOf(4)))
        return s to s.follow(F[at], was, "ganti").map { F.indexOf(it) }.sorted()
    }
    @Test fun follow() {
        val (s, to) = change(0)
        assertEquals(listOf(1, 2), to); assertEquals(listOf(2), change(0, mapOf(1 to 8)).second); assertEquals(listOf(4), change(3).second); assertEquals(emptyList<Int>(), change(5).second)
        assertEquals(listOf(3, 3, 3, 2, 2, 2, 2), F.map { s.edits.getValue(it).members.size })
        assertEquals("ganti", s.notes.getValue(F[1])[Studio.key("m", ArcTypes.RMD)])
        // Ringankan writes a whole model into the copies: the same bounds
        fun light(at: Int): List<Int> { val x = mod(); Model3d.putModel(x, F[at], "m", "Ringankan m", "diringankan", byteArrayOf(9, 9)); return F.indices.filter { x.edits.getValue(F[it]).members[0].data[0].toInt() == 9 } }
        assertEquals(listOf(0, 1, 2), light(0)); assertEquals(listOf(3, 4), light(3)); assertEquals(listOf(6), light(6))
    }

    /**
     * The packages the web studio itself exported in a browser (tools/modstudio/skill_packages.mjs, -Dsb3u.webmods=<its out
     * dir>), made here again by the same steps: the same bytes. Skipped without the folder.
     */
    @Test fun sameAsTheBrowser() {
        val dir = System.getProperty("sb3u.webmods")?.let(::File)?.takeIf { File(it, "matsu-5.sb3umod").isFile }
        assumeTrue("no packages of the web studio (sb3u.webmods)", dir != null && Golden.root != null)
        val box = Model3d.readImport("kotak.glb", File(dir, "kotak.glb").readBytes()) { Gltf.decodePng(it) }; var n = 0; val fails = ArrayList<String>()
        fun same(s: Studio): ByteArray {
            n++; val w = File(dir, "matsu-$n.sb3umod").readBytes()       // its preview.jpg is a photo of the web's 3D view: the same one goes in here
            val b = make(s, ModForm("matsu-web", "Binatang Matsu (uji)", "1.$n", "uji", "Elang ganti warna, babi hutan diganti kotak"), Sb3umod.readPackage(w).files["preview.jpg"]).bytes
            println("matsu-$n: web ${w.size} ${Golden.sha(w).take(16)}, here ${b.size} ${Golden.sha(b).take(16)}")
            if (!b.contentEquals(w)) fails.add("matsu-$n\n  web    ${Json.stringify(Sb3umod.readPackage(w).manifest).take(1500)}\n  kotlin ${Json.stringify(Sb3umod.readPackage(b).manifest).take(1500)}")
            return b
        }
        fun boar(s: Studio) = Chars.open(s, P("_b"), BOAR, null, 512)
        var s = studio()
        recolour(s, P("_ab"), HAWK, 120)
        val om = boar(s); Model3d.applyImport(s, om, box, Model3d.startForm(om.model, box, om.model.objects[0].name))
        val one = same(s)
        s = opened(one); recolour(s, P("_ab"), HAWK, -60)
        s = opened(same(s)); revert(s, P("_ab"), HAWK + "_BM"); Model3d.hidePart(s, P("_b"), BOAR, boar(s).model.objects[0].name); same(s)
        s = opened(one); split(s, 256); same(s)
        s = studio(); motion(s); recolour(s, P("_zab0"), BEAR, 90); recolour(s, P("_ab"), HAWK, 45); same(s)
        assertTrue(fails.joinToString("\n"), fails.isEmpty())
    }
}
