package io.github.dezer04.sb3umodstudio.core

import io.github.dezer04.sb3umodstudio.core.gl.Box3
import io.github.dezer04.sb3umodstudio.core.gl.ShaderGen
import io.github.dezer04.sb3umodstudio.core.gl.ViewerCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class ViewerTest {
    private val files = listOf("nativeWii/rom/player/pl008/pl008_model.arc", "nativeWii/rom/player/pl008/pl008_model_2p.arc", "nativeWii/rom/player/pl008/pl008_wep00.arc",
        "nativeWii/rom/player/pl008/pl008_ev_face.arc", "nativeWii/rom/player/pl000/pl000_model.arc", "nativeWii/rom/player/pl020/pl020_model.arc",
        "nativeWii/rom/player/pl012/pl012_model_2p.arc", "nativeWii/rom/stage/st001/st001.arc", "nativeWii/rom/enemy/m001.arc")

    private fun drawsOf(model: RmdModel) = if (model.draws.isNotEmpty()) model.draws else model.objects.mapIndexed { i, _ -> Draw(0, i, 0, 0, false) }

    /** the studio's materials (GLSL text, state, wraps, order) and fit(), golden from viewer.js */
    @Test fun materials() = Golden.check("viewer") { id ->
        val parts = id.split('|')
        if (parts[0] == "frag") {
            val m = Arc.parse(Golden.read(parts[1])).get(parts[2], ArcTypes.RMD)!!
            val model = Rmd.parse(m.data)
            val dr = drawsOf(model).first { it.obj == parts[3].toInt() && it.mat == parts[4].toInt() }
            val mat = model.materials.first { it.index == dr.mat }
            return@check jo("frag" to ShaderGen.materialFor(mat, dr) { false }.fragment)
        }
        val (p, name) = parts
        val model = Rmd.parse(Arc.parse(Golden.read(p)).get(name, ArcTypes.RMD)!!.data)
        val draws = drawsOf(model)
        val out = ArrayList<Any?>()
        for (dr in draws) {
            val o = model.objects.firstOrNull { it.index == dr.obj } ?: continue
            val mat = model.materials.firstOrNull { it.index == dr.mat } ?: continue
            val vm = ShaderGen.materialFor(mat, dr) { false }
            val st = vm.state
            out.add(listOf(dr.obj, dr.mat, vm.tev, sha256Hex(vm.fragment), st.side, st.transparent, st.blending, st.blendSrc, st.blendDst, st.blendEquation,
                st.depthTest, st.depthWrite, st.depthFunc, vm.renderOrder,
                vm.layers.map { L -> listOf(L.tex, L.role, L.map, vm.wrap(L.layer.wrapS), vm.wrap(L.layer.wrapT)) },
                if (vm.tev) null else listOf(vm.simpleHas!!.toList(), vm.simpleHasAlpha, vm.simpleAlphaCut)))
            check(o.index == dr.obj)
        }
        val cam = ViewerCamera()
        val boxes = draws.mapNotNull { dr -> model.objects.firstOrNull { it.index == dr.obj } }.map { Box3().ofPositions(it.geometry.pos) }
        cam.fit(boxes, model.wrapper.joints)
        jo("draws" to out, "fit" to listOf(cam.position.toList(), cam.target.toList(), cam.near, cam.far, cam.floorVisible, cam.floorY))
    }

    /** the TEV shader text run on the PC (GlslMini) gives what the CPU TEV gives, for every material of the sample */
    @Test fun tevShaderMatchesCpuTev() {
        assumeTrue(Golden.root != null)
        val sample = { map: Int, coord: Int -> doubleArrayOf(((map * 37 + coord * 11) % 100) / 100.0, 0.5 + 0.03 * map, 0.25 + 0.05 * coord, 0.75) }
        val ras0 = doubleArrayOf(0.8, 0.7, 0.6, 0.5)
        var n = 0; var skipped = 0; var discards = 0; var worst = 0.0
        for (p in files) for (m in Arc.parse(Golden.read(p)).members.filter { it.type == ArcTypes.RMD }) {
            for (mat in Rmd.parse(m.data).materials) {
                val gx = mat.gx ?: continue
                val cpu = try { Gx.evalTev(gx, sample, ras0) } catch (e: IllegalStateException) { skipped++; continue }
                val g = GlslMini(Gx.tevFragment(gx), sample, ras0)
                val out = g.run()
                if (g.discarded) discards++
                // the shader text writes the TEV registers / konst colours with 5 decimals (tevFragment's f()), the CPU TEV
                // uses them exactly: the two agree to that rounding
                for (k in 0 until 4) { assertEquals("${m.name} ${mat.name} component $k", cpu[k], out[k], 1e-4); worst = maxOf(worst, Math.abs(cpu[k] - out[k])) }
                n++
            }
        }
        println("TEV shader text vs CPU TEV: $n materials, largest difference $worst (5-decimal constants), $skipped without a CPU TEV, $discards discarded by the alpha test")
        assertTrue(n > 100)
    }

    /** every vertex / fragment shader the viewer can build compiles as GLSL ES 3.00 (glslang) */
    @Test fun shadersValidate() {
        val glslang = File(System.getProperty("sb3u.glslang") ?: "F:/tools/glslang/16.7.0/bin/glslang.exe")
        assumeTrue("glslang not found: $glslang", glslang.isFile && Golden.root != null)
        val dir = File(System.getProperty("java.io.tmpdir"), "sb3ums-glsl").apply { mkdirs() }
        val texts = LinkedHashMap<String, String>()     // text -> stage (vert / frag)
        for (inst in listOf(false, true)) for (sk in listOf(false, true)) texts[ShaderGen.esVertex(inst, sk)] = "vert"
        texts[ShaderGen.ES_SOLID_VERT] = "vert"; texts[ShaderGen.ES_SOLID_INST_VERT] = "vert"; texts[ShaderGen.ES_SOLID_FRAG] = "frag"
        texts[ShaderGen.esFragment(ShaderGen.SIMPLE_FRAG)] = "frag"
        for (p in files) for (m in Arc.parse(Golden.read(p)).members.filter { it.type == ArcTypes.RMD }) {
            val model = Rmd.parse(m.data)
            for (dr in drawsOf(model)) {
                val mat = model.materials.firstOrNull { it.index == dr.mat } ?: continue
                texts[ShaderGen.esFragment(ShaderGen.materialFor(mat, dr) { true }.fragment)] = "frag"
            }
        }
        val fails = ArrayList<String>()
        texts.entries.forEachIndexed { i, (text, stage) ->
            val f = File(dir, "s$i.$stage"); f.writeText(text)
            val pr = ProcessBuilder(glslang.path, f.path).redirectErrorStream(true).start()
            val log = pr.inputStream.bufferedReader().readText()
            pr.waitFor(60, TimeUnit.SECONDS)
            if (pr.exitValue() != 0) fails.add("${f.name}: $log")
        }
        println("glslang: ${texts.size} GLSL ES 3.00 shaders, ${fails.size} failed")
        assertTrue(fails.take(3).joinToString("\n"), fails.isEmpty())
    }

    /**
     * Release check: every shader the character viewer can build for any model of the 30 characters (every ARC under
     * rom/player: costumes, weapon sets, default weapons, cutscene close-ups), each with its textures present or missing,
     * compiles as GLSL ES 3.00 (glslang). Writes the result to build/glslang-characters.txt.
     */
    @Test fun shadersEveryCharacterModel() {
        val glslang = File(System.getProperty("sb3u.glslang") ?: "F:/tools/glslang/16.7.0/bin/glslang.exe")
        assumeTrue("glslang not found: $glslang", glslang.isFile && Golden.root != null)
        val dir = File(System.getProperty("java.io.tmpdir"), "sb3ums-glsl-all").apply { mkdirs() }
        val texts = LinkedHashMap<String, String>()
        for (inst in listOf(false, true)) for (sk in listOf(false, true)) texts[ShaderGen.esVertex(inst, sk)] = "vert"
        texts[ShaderGen.ES_SOLID_VERT] = "vert"; texts[ShaderGen.ES_SOLID_FRAG] = "frag"; texts[ShaderGen.ES_PREVIEW_FRAG] = "frag"
        var arcs = 0; var models = 0; var draws = 0
        for (pl in Golden.list("nativeWii/rom/player").filter { it.startsWith("pl") }) {
            for (f in Golden.list("nativeWii/rom/player/$pl").filter { it.endsWith(".arc") }) {
                val arc = try { Arc.parse(Golden.read("nativeWii/rom/player/$pl/$f")) } catch (e: Exception) { continue }
                arcs++
                for (m in arc.members.filter { it.type == ArcTypes.RMD }) {
                    val model = try { Rmd.parse(m.data) } catch (e: Exception) { continue }
                    models++
                    for (dr in drawsOf(model)) {
                        val mat = model.materials.firstOrNull { it.index == dr.mat } ?: continue
                        draws++
                        for (avail in listOf(true, false)) texts[ShaderGen.esFragment(ShaderGen.materialFor(mat, dr) { avail }.fragment)] = "frag"
                    }
                }
            }
        }
        val fails = ArrayList<String>()
        texts.entries.forEachIndexed { i, (text, stage) ->
            val f = File(dir, "c$i.$stage"); f.writeText(text)
            val pr = ProcessBuilder(glslang.path, f.path).redirectErrorStream(true).start()
            val log = pr.inputStream.bufferedReader().readText()
            pr.waitFor(60, TimeUnit.SECONDS)
            if (pr.exitValue() != 0) fails.add("${f.name}: $log")
        }
        val line = "glslang (every character model): $arcs ARCs, $models models, $draws draws -> ${texts.size} distinct GLSL ES 3.00 shaders " +
            "(${texts.values.count { it == "vert" }} vertex, ${texts.values.count { it == "frag" }} fragment), ${fails.size} failed"
        println(line)
        File("build").mkdirs(); File("build/glslang-characters.txt").writeText(line + "\n" + fails.joinToString("\n"))
        assertTrue(fails.take(3).joinToString("\n"), fails.isEmpty())
    }
}
