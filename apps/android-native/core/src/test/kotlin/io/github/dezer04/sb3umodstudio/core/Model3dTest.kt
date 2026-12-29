package io.github.dezer04.sb3umodstudio.core

import io.github.dezer04.sb3umodstudio.core.studio.Chars
import io.github.dezer04.sb3umodstudio.core.studio.ImportForm
import io.github.dezer04.sb3umodstudio.core.studio.LightTool
import io.github.dezer04.sb3umodstudio.core.studio.ModForm
import io.github.dezer04.sb3umodstudio.core.studio.ModOptions
import io.github.dezer04.sb3umodstudio.core.studio.ModPackage
import io.github.dezer04.sb3umodstudio.core.studio.Model3d
import io.github.dezer04.sb3umodstudio.core.studio.Studio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The Model 3D panel and Ringankan through the code the screens call, against the web's modules (golden "m3dflow"), and
 * packages made here checked by the web's own tools/modstudio/verify_mod.mjs.
 */
class Model3dTest {
    private val P = "nativeWii/rom/player/pl008/pl008_model_2p.arc"
    @Before fun library() {
        assumeTrue(Golden.root != null)
        val dll = File(System.getProperty("sb3u.meshdll") ?: "-")
        assumeTrue("no simplifier for the PC (disc/src/test/host/build_mesh_dll.sh)", dll.isFile)
        Simplifier.loader = { System.load(dll.absolutePath) }
    }
    private fun studio() = Studio(FolderGame(Golden.root!!, original0 = true))
    private fun rmd(s: Studio, p: String = P) = s.getArc(p).members.first { it.type == ArcTypes.RMD }.name
    private fun glb(n: String) = Model3d.readImport(n, javaClass.getResourceAsStream("/glb/$n")!!.readBytes()) { Gltf.decodePng(it) }
    private val moved = ImportForm(px = 3.0, py = -2.5, pz = 1.0, rx = 10.0, ry = -35.0, rz = 5.0, scale = 90.0)

    private class Flow(val s: Studio, val names: List<String>, val mats: List<String>, val steps: List<List<Any?>>, val hat: List<Any?>, val cape: List<Any?>, val light: List<Any?>)
    private fun build(): Flow {
        val s = studio(); val r = rmd(s); val steps = ArrayList<List<Any?>>()
        fun step() { val d = Model3d.bytesNow(s, P, r); steps.add(listOf(Golden.sha(d), d.size)) }
        fun open() = Chars.open(s, P, r, "pl008", 512)
        val m0 = open().model; val names = m0.objects.map { it.name }; val mats = Mdl0Docs.readModel(Model3d.bytesNow(s, P, r)).materials.map { it.name }
        assertEquals("${names[1]} disembunyikan", Model3d.hidePart(s, P, r, names[1])); step()
        val joint = m0.bones.indexOfFirst { it.name == "body_j004" }
        val a = Model3d.applyImport(s, open(), glb("kasa_hat.glb"), moved.copy(joint = joint, material = mats[0], tex = "glb", texSize = 128, noEnv = true, alphaTest = true)); step()
        val b = Model3d.applyImport(s, open(), glb("cape.glb"), ImportForm(replace = true, target = names[2], skin = true, joint = joint, material = mats[0], texSize = 256, doubleSided = true, maxInf = 3)); step()
        val L = LightTool(s, P, r); L.set(LightTool.ALL, 70, true); L.measure()
        val v = L.view(); val note = L.apply(); step()
        assertEquals("diringankan (${idNum(v.tris0)} → ${idNum(v.tris1)} segitiga)", note)
        val texs = s.getArc(P).members.filter { it.type == ArcTypes.TEX && "_m3d" in it.name }.map { it.name }
        fun line(d: io.github.dezer04.sb3umodstudio.core.studio.ImportDone, t: String) = listOf(d.report.name, d.report.tris, d.report.batches, d.report.slotsMax, d.report.envelopesNew, d.report.warnings, t.substringAfterLast('\\'), t)
        return Flow(s, names, mats, steps, line(a, texs.first { it.endsWith("_m3d0_BM") }), line(b, texs.first { it.endsWith("_m3d1_BM") }), listOf(v.tris0, v.tris1))
    }
    private val flow by lazy { build() }

    @Test fun matchesWeb() = Golden.check("m3dflow") { id ->
        when (id) {
            "transform" -> listOf(ImportForm(), moved, ImportForm(px = 0.5, pz = -12.0, rx = 90.0, ry = 180.0, rz = -45.0, scale = 250.0)).map { f ->
                val hat = glb("kasa_hat.glb"); val T = Model3d.transform(hat, f)
                listOf(jo("px" to f.px, "py" to f.py, "pz" to f.pz, "rx" to f.rx, "ry" to f.ry, "rz" to f.rz, "s" to f.scale), T.toList(), Golden.sha(M3dMesh.mergeImport(hat.prims, hat.unit, T, false).pos))
            }
            "edits" -> flow.let { f ->
                jo("names" to f.names, "mats" to f.mats, "steps" to f.steps, "hat" to f.hat, "cape" to f.cape, "light" to f.light,
                    "members" to f.s.getArc(P).members.map { listOf(it.name, it.type, Golden.sha(it.data)) })
            }
            else -> {
                val c = ModPackage.make(flow.s, ModForm("model-tiga", "Model tiga", "1.0", "uji", "uji"), ModOptions(), null); val v = c.verify!!; val a = c.answer!!
                jo("bytes" to Golden.sha(c.pkg.bytes), "len" to c.pkg.bytes.size, "copies" to c.pkg.copies, "files" to c.check.files.map { (p, d) -> listOf(p, Golden.sha(d)) },
                    "refused" to c.check.refused.map { listOf(it.first, it.second) }, "verdict" to v.verdict, "findings" to v.findings.map { listOf(it.level, it.code, it.where, it.text) },
                    "answer" to listOf(a.level, a.title, a.text), "heavy" to c.heavy.map { listOf(it.model, it.times, it.ratio) })
            }
        }
    }

    /** one undo step per change, notes joined, a failed change leaves the mod as it was, a hidden part shown again */
    @Test fun partsAndUndo() {
        val s = studio(); val r = rmd(s); val name = Model3d.parts(Chars.open(s, P, r, "pl008", 512).model)[0].name
        Model3d.hidePart(s, P, r, name)
        assertTrue(Model3d.parts(Chars.open(s, P, r, "pl008", 512).model).first { it.name == name }.hidden)
        Model3d.showPart(s, P, r, name)
        assertFalse(Model3d.parts(Chars.open(s, P, r, "pl008", 512).model).first { it.name == name }.hidden)
        assertEquals(listOf("Sembunyikan $name", "Tampilkan $name"), s.history.undo.map { it.label })
        assertEquals("$name disembunyikan; $name ditampilkan lagi", s.changeRows()[0].rows[0].note)
        try { Model3d.removePart(s, P, r, "tidak_ada"); throw AssertionError("must throw") } catch (e: IllegalArgumentException) { assertEquals("bagian tidak ditemukan: tidak_ada", e.message) }
        assertEquals(2, s.history.undo.size)
        s.history.goto(0); assertTrue(s.edits.isEmpty())
        // a failed change on an untouched file: not in the mod
        try { Model3d.removePart(s, P, r, "tidak_ada") } catch (_: IllegalArgumentException) {}
        assertTrue(s.edits.isEmpty())
    }

    @Test fun importTexts() {
        val s = studio(); val r = rmd(s); val om = Chars.open(s, P, r, "pl008", 512); val hat = glb("kasa_hat.glb"); val f = Model3d.startForm(om.model, hat)
        assertFalse(f.replace); assertFalse(f.skin); assertEquals(hat.unit, f.unit, 0.0)
        val ok = Model3d.analyse(om.model, hat, f)
        assertTrue(ok.info, ok.info.startsWith("kasa_hat.glb · ")); assertTrue(ok.ok)
        val small = Model3d.analyse(om.model, hat, f.copy(unit = 0.01))
        assertFalse(small.ok); assertTrue(small.warnings[0].text, small.warnings[0].text.endsWith("terlalu kecil. Mungkin file memakai satuan cm: pilih \"Satuan file\" = 1."))
        assertFalse(Model3d.analyse(om.model, hat, f.copy(unit = 100000.0)).ok)
        assertTrue(Model3d.startForm(om.model, glb("cape.glb")).skin)
        val rep = Model3d.startForm(om.model, glb("cape.glb"), om.model.objects[2].name)
        assertTrue(rep.replace); assertEquals(om.model.objects[2].name, rep.target); assertTrue(rep.material in Model3d.materials(om.model))
        assertEquals(hat.prims.size, Model3d.preview(om.model, hat, f).size)
        // a whole body takes the place of every part; asked for one part, it is that part
        val body = Model3d.readImport("badan.glb", Model3d.exportGlb(s, om)) { Gltf.decodePng(it) }; val whole = Model3d.startForm(om.model, body)
        assertTrue(whole.replace); assertEquals("*", whole.target); assertTrue(whole.skin)
        assertEquals('i', Model3d.analyse(om.model, body, whole).warnings.first { "badan utuh" in it.text }.kind)
        assertEquals('w', Model3d.analyse(om.model, body, whole.copy(replace = false)).warnings.first { "badan utuh" in it.text }.kind)
        assertEquals(om.model.objects[1].name, Model3d.startForm(om.model, body, om.model.objects[1].name).target)
        assertFalse(Model3d.wholeBody(om.model, hat)); assertFalse(Model3d.wholeBody(om.model, glb("cape.glb"))); assertFalse(Model3d.startForm(om.model, glb("cape.glb")).replace)
        // files that are none, said in words
        for ((b, t) in listOf(ByteArray(0) to "File ini kosong (0 byte)", "halo".toByteArray() to "Bukan file glTF 2.0.", ByteArray(40) to "Bukan file glTF 2.0."))
            try { Model3d.readImport("x.glb", b) { Gltf.decodePng(it) }; throw AssertionError("read") } catch (e: IllegalArgumentException) { assertTrue(e.message, e.message!!.startsWith(t)) }
        assertEquals(listOf("Segitiga", "Titik (unik)", "Matriks per batch", "Ukuran model"), Model3d.budget(s, om).map { it.label })
        assertNull(Model3d.heavy(s, P, r))
        val g = Model3d.exportGlb(s, om); val back = Gltf.primitives(Gltf.readGlb(g))
        assertEquals(om.model.objects.sumOf { it.tris }, back.sumOf { it.index.size / 3 })
    }

    /** the web's checker on packages written by this code: exit 0 = "Aman", 1 = needs care, 2 = will crash */
    @Test fun webCheckerAcceptsOurPackages() {
        val web = System.getProperty("sb3u.repo")?.let { File(it, "tools/modstudio/verify_mod.mjs") }
        assumeTrue("no node or no checker", web != null && web.isFile && try { ProcessBuilder("node", "--version").start().waitFor() == 0 } catch (_: Exception) { false })
        fun check(name: String, bytes: ByteArray, extra: String? = null): Pair<Int, Map<String, Any?>> {
            val out = File(System.getProperty("sb3u.repo"), "out/packages").apply { mkdirs() }; val f = File(out, name); f.writeBytes(bytes)
            val p = ProcessBuilder("node", web!!.path, Golden.root!!.path, f.path, "--json").redirectErrorStream(false).start()
            val text = String(p.inputStream.readBytes(), Charsets.UTF_8); val code = p.waitFor()
            @Suppress("UNCHECKED_CAST") return code to (Json.parse(text) as Map<String, Any?>)
        }
        val c = ModPackage.make(flow.s, ModForm("model-tiga", "Model tiga", "1.0", "uji", "uji"), ModOptions(), null)
        val (code, res) = check("model-tiga-1.0.sb3umod", c.pkg.bytes)
        println("verify_mod.mjs: exit $code, verdict ${res["verdict"]}, ${(res["findings"] as? List<*>)?.size} findings")
        assertEquals("ours and the web's verdict", c.verify!!.verdict, res["verdict"])
        assertTrue("exit $code", code == 0 || code == 1)
        assertEquals(Json.stringify(c.verify!!.toJson()["findings"]), Json.stringify(res["findings"]))
    }
}
