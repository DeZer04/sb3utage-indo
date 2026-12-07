package io.github.dezer04.sb3umodstudio.core

import org.junit.Test
import java.io.File

class ModelEditTest {
    private val nativeRoot: File = File(System.getProperty("sb3u.golden") ?: "src/test/resources/golden").absoluteFile.parentFile.parentFile.parentFile.parentFile.parentFile
    private val glbDir = File(nativeRoot, "core/src/test/resources/glb")

    class Mesh(val pos: FloatArray, val nrm: FloatArray?, val uv: FloatArray, val index: IntArray, val t: DoubleArray = DoubleArray(0))

    private fun box(cx: Double, cy: Double, cz: Double, sx: Double, sy: Double, sz: Double): Mesh {
        val P = ArrayList<Double>(); val N = ArrayList<Double>(); val U = ArrayList<Double>(); val I = ArrayList<Int>()
        val faces = listOf(
            listOf(intArrayOf(1, 0, 0), intArrayOf(0, 1, 0), intArrayOf(0, 0, 1)), listOf(intArrayOf(-1, 0, 0), intArrayOf(0, 1, 0), intArrayOf(0, 0, -1)),
            listOf(intArrayOf(0, 1, 0), intArrayOf(0, 0, 1), intArrayOf(1, 0, 0)), listOf(intArrayOf(0, -1, 0), intArrayOf(0, 0, -1), intArrayOf(1, 0, 0)),
            listOf(intArrayOf(0, 0, 1), intArrayOf(1, 0, 0), intArrayOf(0, 1, 0)), listOf(intArrayOf(0, 0, -1), intArrayOf(-1, 0, 0), intArrayOf(0, 1, 0)))
        for ((n, u, v) in faces) {
            val b = P.size / 3
            for ((a, c) in listOf(-1 to -1, 1 to -1, 1 to 1, -1 to 1)) {
                P.add(cx + (n[0] + a * u[0] + c * v[0]) * sx); P.add(cy + (n[1] + a * u[1] + c * v[1]) * sy); P.add(cz + (n[2] + a * u[2] + c * v[2]) * sz)
                for (k in 0 until 3) N.add(n[k].toDouble())
                U.add((a + 1) / 2.0); U.add((1 - c) / 2.0)
            }
            I.addAll(listOf(b, b + 1, b + 2, b, b + 2, b + 3))
        }
        return Mesh(P.map { it.toFloat() }.toFloatArray(), N.map { it.toFloat() }.toFloatArray(), U.map { it.toFloat() }.toFloatArray(), I.toIntArray())
    }
    private fun tube(a: DoubleArray, b: DoubleArray, r: Double, seg: Int = 8, rings: Int = 6): Mesh {
        val P = ArrayList<Double>(); val N = ArrayList<Double>(); val U = ArrayList<Double>(); val I = ArrayList<Int>(); val t = ArrayList<Double>()
        for (i in 0..rings) {
            val f = i.toDouble() / rings; val c = DoubleArray(3) { k -> a[k] + (b[k] - a[k]) * f }
            for (s in 0 until seg) {
                val ang = 2 * Math.PI * s / seg; val nx = StrictMath.cos(ang); val nz = StrictMath.sin(ang)
                P.add(c[0] + nx * r); P.add(c[1]); P.add(c[2] + nz * r); N.add(nx); N.add(0.0); N.add(nz); U.add(s.toDouble() / seg); U.add(f); t.add(f)
            }
        }
        for (i in 0 until rings) for (s in 0 until seg) {
            val p = i * seg + s; val q = i * seg + (s + 1) % seg
            I.addAll(listOf(p, q + seg, q, p, p + seg, q + seg))
        }
        return Mesh(P.map { it.toFloat() }.toFloatArray(), N.map { it.toFloat() }.toFloatArray(), U.map { it.toFloat() }.toFloatArray(), I.toIntArray(), t.toDoubleArray())
    }
    private fun headBone(bones: List<BoneInfo>): BoneInfo {
        val c = bones.filter { Regex("^(body|head|kubi|face)_j", RegexOption.IGNORE_CASE).containsMatchIn(it.name) }
        return (if (c.isNotEmpty()) c else bones).reduce { m, b -> if (b.bind[7] > m.bind[7]) b else m }
    }
    private fun rep(r: MeshReport) = listOf(r.obj, r.name, r.tris, r.verts, r.batches, r.slotsMax, r.envelopesNew, r.numViewMtx, r.warnings, r.single, r.rigidBone)

    @Test fun mdl0build() = Golden.check("mdl0build") { id ->
        val (p, name) = id.split('|')
        val rm = Arc.parse(Golden.read(p)).get(name, ArcTypes.RMD)!!
        try {
            val doc = Mdl0Docs.readModel(rm.data); val bones = Mdl0Build.boneTable(doc); val hb = headBone(bones); val draws = Mdl0Build.readDraws(doc)
            val mi = doc.materials.indexOfFirst { m -> draws.any { it.mat.toLong() == m.raw.be32(0x0C) } }
            val cl = Mdl0Build.colourLayer(doc, mi); val colour = doc.materials[mi].layers[cl].tex
            val cm = Mdl0Build.cloneMaterial(doc, mi, CloneOptions(name = "acc_test", tex = colour, noEnv = true))
            val cm2 = Mdl0Build.cloneMaterial(doc, mi, CloneOptions(alphaTest = true, cull = 0))
            val hx = hb.bind[3]; val hy = hb.bind[7]; val hz = hb.bind[11]
            val bx = box(hx, hy + 22, hz, 9.0, 4.0, 9.0)
            val r1 = Mdl0Build.addMesh(doc, MeshInput(bx.pos, bx.nrm, bx.uv, null, bx.index, bone = hb.i), MeshOptions(name = "hat_test", material = cm, cloneOf = mi))
            val par = bones[if (hb.parent >= 0) hb.parent else 0]
            val tb = tube(doubleArrayOf(par.bind[3] + 14, par.bind[7], par.bind[11]), doubleArrayOf(hx + 14, hy, hz), 2.5)
            val J = IntArray(tb.t.size * 4); val W = FloatArray(tb.t.size * 4)
            tb.t.forEachIndexed { v, t -> J[4 * v] = par.i; J[4 * v + 1] = hb.i; W[4 * v] = (1 - t).toFloat(); W[4 * v + 1] = t.toFloat() }
            val r2 = Mdl0Build.addMesh(doc, MeshInput(tb.pos, tb.nrm, tb.uv, null, tb.index, joints = J, weights = W),
                MeshOptions(name = "tube_test", material = cm2, cloneOf = mi, doubleSided = true, maxInfluences = 2))
            val nb = box(hx, hy, hz + 10, 3.0, 3.0, 3.0)
            val r3 = Mdl0Build.addMesh(doc, MeshInput(nb.pos, null, nb.uv, null, nb.index, bone = hb.i), MeshOptions(name = "nonrm", material = mi))
            val bytes = Mdl0Docs.writeModel(doc)
            val d2 = Mdl0Docs.readModel(bytes); val hk = d2.objects.indexOfFirst { it.name == "hat_test" }
            Mdl0Build.hideObject(d2, hk); val hidden = Mdl0Docs.writeModel(d2)
            Mdl0Build.removeObject(d2, hk); val removed = Mdl0Docs.writeModel(d2)
            jo("head" to hb.name, "mi" to mi, "cl" to cl, "cm" to cm, "cm2" to cm2, "reports" to listOf(rep(r1), rep(r2), rep(r3)),
                "bytes" to Golden.sha(bytes), "hidden" to Golden.sha(hidden), "removed" to Golden.sha(removed),
                "draws" to Mdl0Build.readDraws(d2).map { listOf(it.list, it.mat, it.obj, it.bone, it.prio) }, "mix" to Mdl0Build.readMix(d2).size,
                "texLinks" to d2.textures.map { t -> listOf(t.name, t.refs.map { it.toList() }) }, "objDraws" to Mdl0Build.objectDraws(d2, 0).size,
                "env" to Mdl0Build.envTexgens(d2, mi), "layout" to Mdl0Build.vtxLayout(d2.objects[0]).map { listOf(it.first, it.second) },
                "normals" to Golden.sha(Mdl0Build.computeNormals(nb.pos, nb.index)))
        } catch (e: IllegalArgumentException) { jo("error" to e.message) }
    }

    @Test fun mdl0edit() = Golden.check("mdl0edit") { id ->
        val (p, name, oi) = id.split('|')
        val rm = Arc.parse(Golden.read(p)).get(name, ArcTypes.RMD)!!; val model = Rmd.parse(rm.data)
        val o = model.objects.first { it.index == oi.toInt() }
        val draw = model.draws.first { it.obj == o.index }; val mat = model.materials.first { it.index == draw.mat }
        val layerTex = mat.layers[0].tex; val dir = rm.name.substring(0, rm.name.lastIndexOf('\\') + 1)
        val res = LinkedHashMap<String, Any?>()
        res["targets"] = Mdl0Edit.splitTargets(model).map { listOf(it.obj, it.name, it.tris, it.materials, it.draws) }
        val g = o.geometry; val ids = Paint.uvIslands(g.index, g.uvi)
        val size = LinkedHashMap<Int, Int>(); for (i in ids) size[i] = (size[i] ?: 0) + 1
        val pick = size.entries.sortedWith { a, b -> b.value - a.value }.take(2).map { it.key }
        val tris = ids.indices.filter { ids[it] in pick }
        res["tris"] = tris.size
        for (fill in listOf(false, true)) {
            val newTex = "${layerTex}_p${o.index}"
            res["part$fill"] = try { val r = Mdl0Edit.splitPart(rm.data, o.index, layerTex, newTex, dir + newTex, fill); listOf(Golden.sha(r.data), r.uvBox, r.material, r.materialIndex) }
                catch (e: IllegalArgumentException) { e.message }
        }
        val newTex = "${layerTex}_i${o.index}".take(40)
        res["islands"] = try { val r = Mdl0Edit.splitIslands(rm.data, o.index, tris, layerTex, newTex, dir + newTex)
            listOf(Golden.sha(r.data), r.uvBox, r.material, r.materialIndex, r.obj, r.objectIndex, r.moved, r.kept) } catch (e: IllegalArgumentException) { e.message }
        res
    }

    private fun matJson(m: GlbMaterial?) = m?.let { jo("name" to it.name, "texture" to it.texture, "texCoord" to it.texCoord, "alphaMode" to it.alphaMode,
        "doubleSided" to it.doubleSided, "colour" to it.colour, "extras" to it.extras) }
    private fun primJson(prims: List<GlbPrim>) = prims.map { p ->
        listOf(p.node, p.mesh, p.prim, p.name, p.extras, matJson(p.material), Golden.sha(p.pos), Golden.sha(p.nrm), Golden.sha(p.uv), Golden.sha(p.col),
            Golden.sha(LE.u32(p.index)), p.joints, p.jointIdx?.let { Golden.sha(LE.u32(it)) }, Golden.sha(p.weights), p.parentJoint, p.ancestors)
    }

    @Test fun gltf() = Golden.check("gltf") { id ->
        val parts = id.split('|')
        when (parts[0]) {
            "model" -> {
                val arc = Arc.parse(Golden.read(parts[1])); val m = arc.get(parts[2], ArcTypes.RMD)!!
                val model = Rmd.parse(m.data); val tex = HashMap<String, Gltf.ExportTex>()
                for (q in model.wrapper.texPaths) { val t = arc.get(q, ArcTypes.TEX) ?: continue; val r = Tex.rgba(t.data, arc.get(q, ArcTypes.PLT)?.data, 0); tex[q.substringAfterLast('\\')] = Gltf.ExportTex(r.rgba, r.w, r.h) }
                val hidden = if (model.objects.size > 2) setOf(model.objects[1].index) else emptySet()
                val glb = Gltf.exportGlb(model, m.short, tex, hidden)
                val g = Gltf.readGlb(glb)
                @Suppress("UNCHECKED_CAST") val images = (g.json["images"] as? List<Any?>) ?: emptyList()
                jo("glb" to Golden.sha(glb), "len" to glb.size, "unit" to Gltf.unit(g), "prims" to primJson(Gltf.primitives(g)),
                    "img" to images.indices.map { i -> val im = Gltf.image(g, i); listOf(im.name, im.mime, Golden.sha(Gltf.decodePng(im.bytes).rgba)) })
            }
            "png" -> {
                val d = Gltf.decodePng(File(nativeRoot.parentFile.parentFile, parts[1]).readBytes())
                jo("w" to d.w, "h" to d.h, "rgba" to Golden.sha(d.rgba), "again" to Golden.sha(Gltf.encodePng(d.rgba, d.w, d.h)))
            }
            else -> { val g = Gltf.readGlb(File(glbDir, parts[1]).readBytes()); jo("unit" to Gltf.unit(g), "prims" to primJson(Gltf.primitives(g))) }
        }
    }

    @Test fun m3dmesh() = Golden.check("m3dmesh") { id ->
        val (glbName, arcName) = id.split('|')
        val T = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0)
        val Tm = doubleArrayOf(0.9, 0.0, 0.0, 0.0, 0.0, 0.9, 0.0, 0.0, 0.0, 0.0, -0.9, 0.0, 3.0, -2.0, 1.0, 1.0)
        data class Job(val skin: Boolean, val joint: String?, val texture: Boolean, val alphaTest: Boolean = false, val noEnv: Boolean = false,
                       val doubleSided: Boolean = false, val maxInf: Int = 0, val mirror: Boolean = false, val replace: String? = null)
        val o = when (glbName) {
            "kasa_hat.glb" -> Job(false, "body_j004", true, alphaTest = true, noEnv = true)
            "cape.glb" -> Job(true, null, true, doubleSided = true, maxInf = 3, mirror = true)
            else -> Job(false, "auto", false, replace = "*")
        }
        val p = "nativeWii/rom/player/pl008/$arcName"; val arc = Arc.parse(Golden.read(p)); val rm = arc.members.first { it.type == ArcTypes.RMD }
        val g = Gltf.readGlb(File(glbDir, glbName).readBytes()); val prims = Gltf.primitives(g)
        val mesh = M3dMesh.mergeImport(prims, Gltf.unit(g), if (o.mirror) Tm else T, o.skin)
        val tex = if (o.texture) { val im = prims.first { it.material != null && it.material.texture >= 0 }; M3dMesh.encodeTexture(Gltf.decodePng(Gltf.image(g, im.material!!.texture).bytes), 128, o.alphaTest) } else null
        val doc = Mdl0Docs.readModel(rm.data); val baseMat = doc.materials[0].name
        try {
            val r = M3dMesh.applyImport(doc, arc, rm.name, ImportParams(mesh, o.skin, o.joint, baseMat, tex, o.noEnv, o.alphaTest, o.doubleSided, o.maxInf, o.replace, glbName.removeSuffix(".glb")))
            val rp = r.report
            jo("mesh" to listOf(Golden.sha(mesh.pos), Golden.sha(mesh.nrm), Golden.sha(mesh.uv), Golden.sha(mesh.col), Golden.sha(LE.u32(mesh.index)), mesh.jointNames,
                mesh.jointIdx?.let { Golden.sha(LE.u16(it)) }, Golden.sha(mesh.weights)),
                "tex" to tex?.let { listOf(it.w, it.h, it.mips, Golden.sha(it.data)) }, "texName" to r.texName, "texPath" to r.texPath,
                "report" to listOf(rp.obj, rp.name, rp.tris, rp.verts, rp.batches, rp.slotsMax, rp.envelopesNew, rp.numViewMtx, rp.warnings, rp.single, rp.rigidBone),
                "rmd" to Golden.sha(Mdl0Docs.writeModel(doc)), "arc" to arc.members.map { it.name })
        } catch (e: IllegalArgumentException) { jo("error" to e.message) }
    }
}
