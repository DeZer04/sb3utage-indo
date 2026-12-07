// glTF 2.0 (.glb) for the studio (port of gltf.js): exportGlb (a parsed RMD as a skinned glTF with embedded PNG
// textures), readGlb, gltfPrimitives (every primitive in the file's rest pose), PNG encode / decode.
// Units: the game works in centimetres, glTF in metres: export scales by 0.01 and marks asset.extras.sb3u.unit = 100.
package io.github.dezer04.sb3umodstudio.core

import java.util.Base64

class GlbFile(val json: Map<String, Any?>, val buffers: List<ByteArray>)
class GlbMaterial(val name: String, val texture: Int, val texCoord: Int, val alphaMode: String, val doubleSided: Boolean, val colour: List<Double>, val extras: Any?)
class GlbPrim(val node: Int, val mesh: Int, val prim: Int, val name: String, val extras: Any?, val material: GlbMaterial?,
              val pos: FloatArray, val nrm: FloatArray?, val uv: FloatArray?, val col: FloatArray?, val index: IntArray,
              val joints: List<String>?, val jointIdx: IntArray?, val weights: FloatArray?, val parentJoint: String?, val ancestors: List<String>)
class GlbImage(val bytes: ByteArray, val mime: String, val name: String)

@Suppress("UNCHECKED_CAST")
object Gltf {
    private const val UNIT = 0.01

    // -------------------------------------------------------------------------------------------- PNG
    private val CRC = IntArray(256) { n -> var c = n; repeat(8) { c = if (c and 1 != 0) (0xEDB88320.toInt() xor (c ushr 1)) else c ushr 1 }; c }
    private fun crc32(b: ByteArray, s: Int, e: Int): Int { var c = -1; for (i in s until e) c = CRC[(c xor b[i].toInt()) and 255] xor (c ushr 8); return c.inv() }

    /** RGBA8 -> PNG bytes (filter 0, zlib level 6) */
    fun encodePng(rgba: ByteArray, w: Int, h: Int): ByteArray {
        val raw = ByteArray((w * 4 + 1) * h)
        for (y in 0 until h) rgba.copyInto(raw, y * (w * 4 + 1) + 1, y * w * 4, (y + 1) * w * 4)
        val idat = Fflate.zlib(raw, 6)
        fun chunk(type: String, data: ByteArray): ByteArray {
            val c = ByteArray(12 + data.size); c.put32(0, data.size); latin1(type).copyInto(c, 4); data.copyInto(c, 8)
            c.put32(8 + data.size, crc32(c, 4, 8 + data.size)); return c
        }
        val ihdr = ByteArray(13); ihdr.put32(0, w); ihdr.put32(4, h); ihdr[8] = 8; ihdr[9] = 6
        return concat(listOf(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10), chunk("IHDR", ihdr), chunk("IDAT", idat), chunk("IEND", ByteArray(0))))
    }

    /** PNG (8-bit grey / grey+alpha / RGB / RGBA / palette, not interlaced) -> RGBA */
    fun decodePng(b: ByteArray): Rgba {
        var p = 8; var w = 0; var h = 0; var depth = 0; var ct = 0; var inter = 0
        var pal: ByteArray? = null; var trns: ByteArray? = null
        val idat = ArrayList<ByteArray>()
        while (p < b.size) {
            val n = b.s32(p); val type = latin1Str(b, p + 4, p + 8); val d = b.copyOfRange(p + 8, minOf(b.size, p + 8 + n))
            when (type) {
                "IHDR" -> { w = b.s32(p + 8); h = b.s32(p + 12); depth = d.u8(8); ct = d.u8(9); inter = d.u8(12) }
                "PLTE" -> pal = d; "tRNS" -> trns = d; "IDAT" -> idat.add(d)
            }
            if (type == "IEND") break
            p += 12 + n
        }
        if (depth != 8 || inter != 0) throw IllegalArgumentException("PNG ini tidak didukung (harus 8-bit, tanpa interlace)")
        val bpp = mapOf(0 to 1, 2 to 3, 3 to 1, 4 to 2, 6 to 4)[ct] ?: throw IllegalArgumentException("PNG ini tidak didukung (harus 8-bit, tanpa interlace)")
        val stride = w * bpp
        val raw = Fflate.unzlib(concat(idat)); val px = ByteArray(stride * h)
        for (y in 0 until h) {
            val f = raw.u8(y * (stride + 1)); val s0 = y * (stride + 1) + 1; val r0 = y * stride; val u0 = (y - 1) * stride
            for (i in 0 until stride) {
                val a = if (i >= bpp) px.u8(r0 + i - bpp) else 0
                val c = if (y > 0) px.u8(u0 + i) else 0
                val cc = if (y > 0 && i >= bpp) px.u8(u0 + i - bpp) else 0
                var v = raw.u8(s0 + i)
                when (f) {
                    1 -> v += a; 2 -> v += c; 3 -> v += (a + c) shr 1
                    4 -> { val pp = a + c - cc; val pa = Math.abs(pp - a); val pb = Math.abs(pp - c); val pc = Math.abs(pp - cc); v += if (pa <= pb && pa <= pc) a else if (pb <= pc) c else cc }
                }
                px[r0 + i] = v.toByte()
            }
        }
        val rgba = ByteArray(w * h * 4)
        for (i in 0 until w * h) {
            var r: Int; var g: Int; var bl: Int; var al = 255
            when (ct) {
                0 -> { r = px.u8(i); g = r; bl = r }
                4 -> { r = px.u8(2 * i); g = r; bl = r; al = px.u8(2 * i + 1) }
                2 -> { r = px.u8(3 * i); g = px.u8(3 * i + 1); bl = px.u8(3 * i + 2) }
                6 -> { r = px.u8(4 * i); g = px.u8(4 * i + 1); bl = px.u8(4 * i + 2); al = px.u8(4 * i + 3) }
                else -> { val k = px.u8(i); val pl = pal!!; r = pl.u8(3 * k); g = pl.u8(3 * k + 1); bl = pl.u8(3 * k + 2); al = trns?.let { t -> if (k < t.size) t.u8(k) else 255 } ?: 255 }
            }
            rgba[4 * i] = r.toByte(); rgba[4 * i + 1] = g.toByte(); rgba[4 * i + 2] = bl.toByte(); rgba[4 * i + 3] = al.toByte()
        }
        return Rgba(rgba, w, h)
    }

    // -------------------------------------------------------------------------------------------- export
    /** the layer of a material that carries the colour (the first lit stage that samples by UV) */
    fun colourLayerOf(mat: Material): TexLayer? {
        val gx = mat.gx
        if (gx != null) for (st in gx.stages) {
            if (st.tex == 0) continue
            val tg = gx.texgens.getOrNull(st.coord)
            if (tg != null && (tg.src == 1 || tg.src == 3 || tg.src == 4)) continue
            val c = st.color
            if (8 in intArrayOf(c.a, c.b, c.c, c.d)) { mat.layers.firstOrNull { it.map == st.map }?.let { return it } }
        }
        return mat.layers.firstOrNull { Regex("_BM\\d*$", RegexOption.IGNORE_CASE).containsMatchIn(it.tex) }
            ?: mat.layers.firstOrNull { Regex("_MM\\d*$", RegexOption.IGNORE_CASE).containsMatchIn(it.tex) } ?: mat.layers.firstOrNull()
    }
    private fun m34to44(m: DoubleArray) = listOf(m[0], m[4], m[8], 0.0, m[1], m[5], m[9], 0.0, m[2], m[6], m[10], 0.0, m[3], m[7], m[11], 1.0)
    fun inv34(m: DoubleArray): DoubleArray {
        val a = m[0]; val b = m[1]; val c = m[2]; val d = m[3]; val e = m[4]; val f = m[5]; val g = m[6]; val h = m[7]; val i = m[8]; val j = m[9]; val k = m[10]; val l = m[11]
        val A = f * k - g * j; val B = -(e * k - g * i); val C = e * j - f * i; val det = a * A + b * B + c * C
        if (Math.abs(det) < 1e-12) return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        val r = 1 / det
        val R = doubleArrayOf(A * r, -(b * k - c * j) * r, (b * g - c * f) * r, 0.0, B * r, (a * k - c * i) * r, -(a * g - c * e) * r, 0.0,
            C * r, -(a * j - b * i) * r, (a * f - b * e) * r, 0.0)
        R[3] = -(R[0] * d + R[1] * h + R[2] * l); R[7] = -(R[4] * d + R[5] * h + R[6] * l); R[11] = -(R[8] * d + R[9] * h + R[10] * l)
        return R
    }
    private fun mul34(a: DoubleArray, b: DoubleArray) = DoubleArray(12) { q ->
        val r = q / 4; val c = q % 4
        a[4 * r] * b[c] + a[4 * r + 1] * b[4 + c] + a[4 * r + 2] * b[8 + c] + (if (c == 3) a[4 * r + 3] else 0.0)
    }
    /** scaleT: the translation x 0.01; `f32` = the matrix is a Float32Array copy in the JS (the stores round to float) */
    private fun scaleT(m: DoubleArray, f32: Boolean): DoubleArray {
        val o = m.copyOf()
        for (k in intArrayOf(3, 7, 11)) { o[k] = o[k] * UNIT; if (f32) o[k] = o[k].toFloat().toDouble() }
        return o
    }

    class ExportTex(val rgba: ByteArray, val w: Int, val h: Int)

    /** a parsed model as a .glb: one primitive per draw (object x material), the skeleton, skin, colour textures as PNG */
    fun exportGlb(model: RmdModel, name: String = "model", textures: Map<String, ExportTex>? = null, hidden: Set<Int>? = null): ByteArray {
        val bin = ArrayList<ByteArray>(); val views = ArrayList<LinkedHashMap<String, Any?>>(); val accessors = ArrayList<LinkedHashMap<String, Any?>>()
        var binLen = 0
        fun addView(bytes: ByteArray, target: Int? = null): Int {
            val pad = (4 - (binLen % 4)) % 4
            if (pad != 0) { bin.add(ByteArray(pad)); binLen += pad }
            val v = jo("buffer" to 0, "byteOffset" to binLen, "byteLength" to bytes.size); if (target != null) v["target"] = target
            views.add(v); bin.add(bytes); binLen += bytes.size
            return views.size - 1
        }
        val NC = mapOf("SCALAR" to 1, "VEC2" to 2, "VEC3" to 3, "VEC4" to 4, "MAT4" to 16)
        fun addAcc(bytes: ByteArray, elems: Int, type: String, ctype: Int, target: Int?, extra: Map<String, Any?> = emptyMap()): Int {
            val a = jo("bufferView" to addView(bytes, target), "componentType" to ctype, "count" to elems / NC.getValue(type), "type" to type)
            a.putAll(extra); accessors.add(a)
            return accessors.size - 1
        }
        val bones = model.bones
        val nodes = bones.map { jo("name" to it.name) }.toMutableList()
        val roots = ArrayList<Int>()
        bones.forEachIndexed { i, b ->
            val bind = DoubleArray(12) { b.bind[it].toDouble() }
            val local = if (b.parent >= 0) mul34(inv34(DoubleArray(12) { bones[b.parent].bind[it].toDouble() }), bind) else bind
            nodes[i]["matrix"] = m34to44(scaleT(local, b.parent < 0))
            if (b.parent >= 0) { @Suppress("UNCHECKED_CAST") (nodes[b.parent].getOrPut("children") { ArrayList<Int>() } as MutableList<Int>).add(i) } else roots.add(i)
        }
        val ibm = FloatArray(16 * bones.size)
        bones.forEachIndexed { i, b -> m34to44(scaleT(inv34(DoubleArray(12) { b.bind[it].toDouble() }), false)).forEachIndexed { k, v -> ibm[16 * i + k] = v.toFloat() } }
        val ibmAcc = addAcc(LE.f32(ibm), ibm.size, "MAT4", 5126, null)
        val images = ArrayList<LinkedHashMap<String, Any?>>(); val texs = ArrayList<LinkedHashMap<String, Any?>>(); val materials = ArrayList<LinkedHashMap<String, Any?>>()
        val matOf = HashMap<String, Int>(); val imgOf = HashMap<String, Int>()
        fun texIndex(tname: String): Int {
            imgOf[tname]?.let { return it }
            val t = textures?.get(tname) ?: return -1
            images.add(jo("name" to tname, "mimeType" to "image/png", "bufferView" to addView(encodePng(t.rgba, t.w, t.h))))
            texs.add(jo("source" to images.size - 1, "sampler" to 0, "name" to tname))
            imgOf[tname] = texs.size - 1
            return texs.size - 1
        }
        fun material(mat: Material, xlu: Boolean): Int {
            val key = mat.index.toString() + (if (xlu) "x" else "")
            matOf[key]?.let { return it }
            val L = colourLayerOf(mat); val ti = if (L != null) texIndex(L.tex) else -1
            val ac = mat.gx?.alphaCmp; val test = ac != null && ac.set && !(ac.comp0 == 7 && ac.comp1 == 7)
            val pbr = jo("baseColorFactor" to listOf(1, 1, 1, 1), "metallicFactor" to 0, "roughnessFactor" to 1)
            if (ti >= 0) pbr["baseColorTexture"] = jo("index" to ti)
            val m = jo("name" to mat.name, "pbrMetallicRoughness" to pbr, "doubleSided" to (mat.cull == 0),
                "extras" to jo("sb3u" to jo("material" to mat.name, "colourTexture" to L?.tex)))
            if (xlu || mat.xlu || (mat.gx?.blend?.enable ?: 0) != 0) m["alphaMode"] = "BLEND" else if (test) { m["alphaMode"] = "MASK"; m["alphaCutoff"] = 0.5 }
            materials.add(m); matOf[key] = materials.size - 1
            return materials.size - 1
        }
        val prims = ArrayList<LinkedHashMap<String, Any?>>()
        val draws = if (model.draws.isNotEmpty()) model.draws else model.objects.map { Draw(model.materials.firstOrNull()?.index ?: 0, it.index, 0, 0, false) }
        val done = HashSet<String>()
        for (d in draws) {
            val o = model.objects.firstOrNull { it.index == d.obj }; val mat = model.materials.firstOrNull { it.index == d.mat }
            if (o == null || mat == null || "${o.index}:${mat.index}" in done || (hidden != null && o.index in hidden)) continue
            done.add("${o.index}:${mat.index}")
            val g = o.geometry; val nv = g.pos.size / 3
            val pos = FloatArray(nv * 3) { (g.pos[it] * UNIT).toFloat() }
            val lo = doubleArrayOf(1e9, 1e9, 1e9); val hi = doubleArrayOf(-1e9, -1e9, -1e9)
            for (i in pos.indices) { lo[i % 3] = minOf(lo[i % 3], pos[i].toDouble()); hi[i % 3] = maxOf(hi[i % 3], pos[i].toDouble()) }
            val attributes = jo("POSITION" to addAcc(LE.f32(pos), pos.size, "VEC3", 5126, 34962, jo("min" to lo.toList(), "max" to hi.toList())))
            g.nrm?.let { attributes["NORMAL"] = addAcc(LE.f32(it), it.size, "VEC3", 5126, 34962) }
            g.uv?.let { attributes["TEXCOORD_0"] = addAcc(LE.f32(it), it.size, "VEC2", 5126, 34962) }
            g.uv1?.let { attributes["TEXCOORD_1"] = addAcc(LE.f32(it), it.size, "VEC2", 5126, 34962) }
            g.col?.let { attributes["COLOR_0"] = addAcc(LE.f32(it), it.size, "VEC4", 5126, 34962) }
            attributes["JOINTS_0"] = addAcc(LE.u16(g.skinI), g.skinI.size, "VEC4", 5123, 34962)
            attributes["WEIGHTS_0"] = addAcc(LE.f32(g.skinW), g.skinW.size, "VEC4", 5126, 34962)
            val big = nv > 65535
            val idxBytes = if (big) LE.u32(g.index) else LE.u16(g.index)
            val indices = addAcc(idxBytes, g.index.size, "SCALAR", if (big) 5125 else 5123, 34963)
            val matI = material(mat, d.xlu)
            prims.add(jo("attributes" to attributes, "indices" to indices, "material" to matI, "mode" to 4,
                "extras" to jo("sb3u" to jo("object" to o.name, "objectIndex" to o.index))))
        }
        val meshNode = nodes.size
        nodes.add(jo("name" to name, "mesh" to 0, "skin" to 0))
        val skin = jo("name" to name + "_skeleton", "joints" to bones.indices.toList(), "inverseBindMatrices" to ibmAcc)
        if (roots.size == 1) skin["skeleton"] = roots[0]
        val buffer = jo("byteLength" to 0)
        val json = jo(
            "asset" to jo("version" to "2.0", "generator" to "SB3Utage Mod Studio",
                "extras" to jo("sb3u" to jo("unit" to 1 / UNIT, "model" to name, "note" to "Sengoku BASARA 3 Utage model; joints keep the game names"))),
            "scene" to 0, "scenes" to listOf(jo("name" to name, "nodes" to roots + meshNode)), "nodes" to nodes,
            "meshes" to listOf(jo("name" to name, "primitives" to prims)), "skins" to listOf(skin),
            "accessors" to accessors, "bufferViews" to views, "buffers" to listOf(buffer))
        if (materials.isNotEmpty()) json["materials"] = materials
        if (texs.isNotEmpty()) { json["textures"] = texs; json["images"] = images; json["samplers"] = listOf(jo("magFilter" to 9729, "minFilter" to 9987, "wrapS" to 10497, "wrapT" to 10497)) }
        val binPad = (4 - (binLen % 4)) % 4
        buffer["byteLength"] = binLen + binPad
        val js = Json.stringify(json).toByteArray(Charsets.UTF_8); val jsPad = (4 - (js.size % 4)) % 4
        val total = 12 + 8 + js.size + jsPad + 8 + binLen + binPad
        val out = ByteArray(total)
        fun le32(o: Int, v: Int) { out[o] = v.toByte(); out[o + 1] = (v ushr 8).toByte(); out[o + 2] = (v ushr 16).toByte(); out[o + 3] = (v ushr 24).toByte() }
        le32(0, 0x46546C67); le32(4, 2); le32(8, total)
        le32(12, js.size + jsPad); le32(16, 0x4E4F534A)
        js.copyInto(out, 20); out.fill(0x20, 20 + js.size, 20 + js.size + jsPad)
        var o = 20 + js.size + jsPad
        le32(o, binLen + binPad); le32(o + 4, 0x004E4942); o += 8
        for (b in bin) { b.copyInto(out, o); o += b.size }
        return out
    }

    // -------------------------------------------------------------------------------------------- import
    private fun le32(b: ByteArray, o: Int) = (b.u8(o)) or (b.u8(o + 1) shl 8) or (b.u8(o + 2) shl 16) or (b.u8(o + 3) shl 24)

    /** .glb or .gltf (with data: URIs) -> json + buffers */
    fun readGlb(bytes: ByteArray): GlbFile {
        var json: Map<String, Any?>? = null; var bin: ByteArray? = null
        if (bytes.size >= 12 && le32(bytes, 0) == 0x46546C67) {
            if (le32(bytes, 4) != 2) throw IllegalArgumentException("glTF ini bukan versi 2.0")
            var p = 12
            while (p + 8 <= bytes.size) {
                val len = le32(bytes, p); val type = le32(bytes, p + 4); val d = bytes.copyOfRange(p + 8, minOf(bytes.size, p + 8 + len))
                if (type == 0x4E4F534A) json = Json.parse(String(d, Charsets.UTF_8)) as Map<String, Any?> else if (type == 0x004E4942) bin = d
                p += 8 + len
            }
        } else json = Json.parse(String(bytes, Charsets.UTF_8)) as? Map<String, Any?>
        val asset = json?.get("asset") as? Map<String, Any?>
        if (json == null || asset == null || !((asset["version"] as? String) ?: "").startsWith("2.")) throw IllegalArgumentException("Bukan file glTF 2.0.")
        val buffers = ((json["buffers"] as? List<Map<String, Any?>>) ?: emptyList()).mapIndexed { i, b ->
            val uri = b["uri"] as? String
            if (!b.containsKey("uri")) { if (i == 0 && bin != null) bin!! else throw IllegalArgumentException("buffer glTF tidak ada") }
            else {
                val m = Regex("^data:[^;]*;base64,(.*)$").find(uri ?: "") ?: throw IllegalArgumentException("glTF dengan file .bin terpisah: ekspor dari Blender sebagai \"glTF Binary (.glb)\".")
                Base64.getDecoder().decode(m.groupValues[1])
            }
        }
        return GlbFile(json, buffers)
    }

    private fun num(v: Any?): Double? = (v as? Number)?.toDouble()
    private fun int(v: Any?): Int? = num(v)?.toInt()
    private val NCOMP = mapOf("SCALAR" to 1, "VEC2" to 2, "VEC3" to 3, "VEC4" to 4, "MAT4" to 16)

    /** an accessor as floats (normalized integers scaled) */
    fun accessor(g: GlbFile, i: Int): FloatArray = accessorRaw(g, i, false).let { a -> FloatArray(a.size) { a[it].toFloat() } }
    /** an accessor's integers (Uint32 semantics) */
    fun accessorInts(g: GlbFile, i: Int): IntArray = accessorRaw(g, i, true).let { a -> IntArray(a.size) { a[it].toLong().toInt() } }

    private fun accessorRaw(g: GlbFile, i: Int, ints: Boolean): DoubleArray {
        val a = (g.json["accessors"] as List<Map<String, Any?>>)[i]
        if (a["sparse"] != null) throw IllegalArgumentException("accessor glTF \"sparse\" belum didukung (matikan Shape Keys / kompresi di Blender)")
        val n = NCOMP.getValue(a["type"] as String); val count = int(a["count"])!!
        val out = DoubleArray(count * n)
        val bvI = int(a["bufferView"]) ?: return out
        val v = (g.json["bufferViews"] as List<Map<String, Any?>>)[bvI]; val buf = g.buffers[int(v["buffer"]) ?: 0]
        val ctype = int(a["componentType"])!!
        val size = mapOf(5120 to 1, 5121 to 1, 5122 to 2, 5123 to 2, 5125 to 4, 5126 to 4).getValue(ctype)
        val stride = int(v["byteStride"])?.takeIf { it != 0 } ?: (size * n)
        val base = (int(v["byteOffset"]) ?: 0) + (int(a["byteOffset"]) ?: 0)
        val norm = a["normalized"] == true
        for (e in 0 until count) for (k in 0 until n) {
            val o = base + e * stride + k * size
            var x: Double
            when (ctype) {
                5120 -> { x = buf[o].toDouble(); if (norm && !ints) x = maxOf(x / 127, -1.0) }
                5121 -> { x = buf.u8(o).toDouble(); if (norm && !ints) x /= 255 }
                5122 -> { x = ((buf.u8(o) or (buf.u8(o + 1) shl 8)).toShort()).toDouble(); if (norm && !ints) x = maxOf(x / 32767, -1.0) }
                5123 -> { x = (buf.u8(o) or (buf.u8(o + 1) shl 8)).toDouble(); if (norm && !ints) x /= 65535 }
                5125 -> x = (le32(buf, o).toLong() and 0xFFFFFFFFL).toDouble()
                else -> x = java.lang.Float.intBitsToFloat(le32(buf, o)).toDouble()
            }
            out[e * n + k] = if (ints) (x.toLong() and 0xFFFFFFFFL).toDouble() else x
        }
        return out
    }

    private val I44 = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0)
    private fun mul44(a: DoubleArray, b: DoubleArray): DoubleArray {
        val o = DoubleArray(16)
        for (c in 0 until 4) for (r in 0 until 4) for (k in 0 until 4) o[c * 4 + r] += a[k * 4 + r] * b[c * 4 + k]
        return o
    }
    private fun trs(n: Map<String, Any?>): DoubleArray {
        (n["matrix"] as? List<Any?>)?.let { m -> return DoubleArray(16) { num(m[it])!! } }
        val r = (n["rotation"] as? List<Any?>)?.map { num(it)!! } ?: listOf(0.0, 0.0, 0.0, 1.0)
        val s = (n["scale"] as? List<Any?>)?.map { num(it)!! } ?: listOf(1.0, 1.0, 1.0)
        val t = (n["translation"] as? List<Any?>)?.map { num(it)!! } ?: listOf(0.0, 0.0, 0.0)
        val x = r[0]; val y = r[1]; val z = r[2]; val w = r[3]; val sx = s[0]; val sy = s[1]; val sz = s[2]
        return doubleArrayOf((1 - 2 * (y * y + z * z)) * sx, 2 * (x * y + z * w) * sx, 2 * (x * z - y * w) * sx, 0.0,
            2 * (x * y - z * w) * sy, (1 - 2 * (x * x + z * z)) * sy, 2 * (y * z + x * w) * sy, 0.0,
            2 * (x * z + y * w) * sz, 2 * (y * z - x * w) * sz, (1 - 2 * (x * x + y * y)) * sz, 0.0, t[0], t[1], t[2], 1.0)
    }
    private fun tp(m: DoubleArray, x: Double, y: Double, z: Double) = doubleArrayOf(m[0] * x + m[4] * y + m[8] * z + m[12], m[1] * x + m[5] * y + m[9] * z + m[13], m[2] * x + m[6] * y + m[10] * z + m[14])
    private fun tn(m: DoubleArray, x: Double, y: Double, z: Double): DoubleArray {
        val a = m[0] * x + m[4] * y + m[8] * z; val b = m[1] * x + m[5] * y + m[9] * z; val c = m[2] * x + m[6] * y + m[10] * z
        val l = JsMath.hypot(a, b, c).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
        return doubleArrayOf(a / l, b / l, c / l)
    }

    class NodeWorld(val world: List<DoubleArray>, val parent: IntArray)
    fun nodeWorld(g: GlbFile): NodeWorld {
        val nodes = (g.json["nodes"] as? List<Map<String, Any?>>) ?: emptyList()
        val parent = IntArray(nodes.size) { -1 }; val world = arrayOfNulls<DoubleArray>(nodes.size)
        nodes.forEachIndexed { i, n -> ((n["children"] as? List<Any?>) ?: emptyList()).forEach { c -> parent[int(c)!!] = i } }
        fun get(i: Int): DoubleArray { world[i]?.let { return it }; val w = if (parent[i] >= 0) mul44(get(parent[i]), trs(nodes[i])) else trs(nodes[i]); world[i] = w; return w }
        nodes.indices.forEach { get(it) }
        return NodeWorld(world.map { it!! }, parent)
    }

    /** every triangle primitive of the default scene in the file's rest pose, glTF units (metres) */
    fun primitives(g: GlbFile): List<GlbPrim> {
        val J = g.json; val nw = nodeWorld(g); val world = nw.world; val parent = nw.parent
        val out = ArrayList<GlbPrim>()
        val nodes = (J["nodes"] as? List<Map<String, Any?>>) ?: emptyList()
        val skins = (J["skins"] as? List<Map<String, Any?>>) ?: emptyList()
        val jointNodes = skins.flatMap { s -> (s["joints"] as List<Any?>).map { int(it)!! } }.toHashSet()
        val sceneNodes = HashSet<Int>()
        fun walk(i: Int) { sceneNodes.add(i); for (c in (nodes[i]["children"] as? List<Any?>) ?: emptyList()) walk(int(c)!!) }
        val scenes = J["scenes"] as? List<Map<String, Any?>>
        val scene = scenes?.getOrNull(int(J["scene"]) ?: 0)
        val rootList = if (scene != null) (scene["nodes"] as List<Any?>).map { int(it)!! } else nodes.indices.filter { parent[it] < 0 }
        for (r in rootList) walk(r)
        val meshes = (J["meshes"] as? List<Map<String, Any?>>) ?: emptyList()
        val materials = J["materials"] as? List<Map<String, Any?>>
        val textures = J["textures"] as? List<Map<String, Any?>>
        nodes.forEachIndexed { ni, n ->
            val meshI = int(n["mesh"]) ?: return@forEachIndexed
            if (ni !in sceneNodes) return@forEachIndexed
            val mesh = meshes[meshI]; val skin = int(n["skin"])?.let { skins[it] }
            var pj = parent[ni]; while (pj >= 0 && pj !in jointNodes) pj = parent[pj]
            val ancestors = ArrayList<String>(); run { var a = parent[ni]; while (a >= 0) { (nodes[a]["name"] as? String)?.takeIf { it.isNotEmpty() }?.let { ancestors.add(it) }; a = parent[a] } }
            var jointMats: List<DoubleArray>? = null
            if (skin != null) {
                val ibm = int(skin["inverseBindMatrices"])?.let { accessor(g, it) }
                jointMats = (skin["joints"] as List<Any?>).mapIndexed { k, jn -> mul44(world[int(jn)!!], if (ibm != null) DoubleArray(16) { ibm[16 * k + it].toDouble() } else I44) }
            }
            val prims = mesh["primitives"] as List<Map<String, Any?>>
            prims.forEachIndexed { pi, p ->
                if ((int(p["mode"]) ?: 4) != 4) return@forEachIndexed
                val A = p["attributes"] as Map<String, Any?>
                val posI = int(A["POSITION"]) ?: return@forEachIndexed
                val P = accessor(g, posI); val nv = P.size / 3
                val N = int(A["NORMAL"])?.let { accessor(g, it) }
                val UV = int(A["TEXCOORD_0"])?.let { accessor(g, it) }
                var C = int(A["COLOR_0"])?.let { accessor(g, it) }
                if (C != null && C.size == nv * 3) { val c4 = FloatArray(nv * 4); for (v in 0 until nv) { C.copyInto(c4, 4 * v, 3 * v, 3 * v + 3); c4[4 * v + 3] = 1f }; C = c4 }
                val idx = int(p["indices"])?.let { accessorInts(g, it) } ?: IntArray(nv) { it }
                val pos = FloatArray(nv * 3); val nrm = if (N != null) FloatArray(nv * 3) else null
                var jIdx: IntArray? = null; var jW: FloatArray? = null
                if (skin != null && A["JOINTS_0"] != null && A["WEIGHTS_0"] != null) {
                    jIdx = accessorInts(g, int(A["JOINTS_0"])!!); jW = accessor(g, int(A["WEIGHTS_0"])!!)
                    for (v in 0 until nv) {
                        var x = 0.0; var y = 0.0; var z = 0.0; var nx = 0.0; var ny = 0.0; var nz = 0.0; var ws = 0.0
                        for (k in 0 until 4) {
                            val w = jW[4 * v + k].toDouble(); if (w == 0.0 || w.isNaN()) continue
                            val M = jointMats!![jIdx[4 * v + k]]
                            val q = tp(M, P[3 * v].toDouble(), P[3 * v + 1].toDouble(), P[3 * v + 2].toDouble()); x += w * q[0]; y += w * q[1]; z += w * q[2]; ws += w
                            if (N != null) { val r = tn(M, N[3 * v].toDouble(), N[3 * v + 1].toDouble(), N[3 * v + 2].toDouble()); nx += w * r[0]; ny += w * r[1]; nz += w * r[2] }
                        }
                        if (ws == 0.0) { val q = tp(world[ni], P[3 * v].toDouble(), P[3 * v + 1].toDouble(), P[3 * v + 2].toDouble()); x = q[0]; y = q[1]; z = q[2]; ws = 1.0 }
                        pos[3 * v] = (x / ws).toFloat(); pos[3 * v + 1] = (y / ws).toFloat(); pos[3 * v + 2] = (z / ws).toFloat()
                        if (nrm != null) { val l = JsMath.hypot(nx, ny, nz).let { if (it == 0.0 || it.isNaN()) 1.0 else it }; nrm[3 * v] = (nx / l).toFloat(); nrm[3 * v + 1] = (ny / l).toFloat(); nrm[3 * v + 2] = (nz / l).toFloat() }
                    }
                } else {
                    val M = world[ni]
                    for (v in 0 until nv) {
                        val q = tp(M, P[3 * v].toDouble(), P[3 * v + 1].toDouble(), P[3 * v + 2].toDouble())
                        for (k in 0 until 3) pos[3 * v + k] = q[k].toFloat()
                        if (N != null) { val r = tn(M, N[3 * v].toDouble(), N[3 * v + 1].toDouble(), N[3 * v + 2].toDouble()); for (k in 0 until 3) nrm!![3 * v + k] = r[k].toFloat() }
                    }
                }
                val W = world[ni]
                val det = W[0] * (W[5] * W[10] - W[9] * W[6]) - W[4] * (W[1] * W[10] - W[9] * W[2]) + W[8] * (W[1] * W[6] - W[5] * W[2])
                val index = idx.copyOf()
                if (det < 0 && skin == null) { var t = 0; while (t + 2 < index.size) { val s = index[t + 1]; index[t + 1] = index[t + 2]; index[t + 2] = s; t += 3 } }
                val mat = int(p["material"])?.let { materials!![it] }
                val pbr = mat?.get("pbrMetallicRoughness") as? Map<String, Any?>
                val bct = pbr?.get("baseColorTexture") as? Map<String, Any?>
                val meshName = (mesh["name"] as? String)?.takeIf { it.isNotEmpty() } ?: (n["name"] as? String)?.takeIf { it.isNotEmpty() } ?: "mesh"
                val material = if (mat == null) null else GlbMaterial((mat["name"] as? String)?.takeIf { it.isNotEmpty() } ?: "material",
                    if (bct != null) int(textures!![int(bct["index"])!!]["source"]) ?: -1 else -1, if (bct != null) int(bct["texCoord"]) ?: 0 else 0,
                    (mat["alphaMode"] as? String)?.takeIf { it.isNotEmpty() } ?: "OPAQUE", mat["doubleSided"] == true,
                    (pbr?.get("baseColorFactor") as? List<Any?>)?.map { num(it)!! } ?: listOf(1.0, 1.0, 1.0, 1.0), mat["extras"])
                out.add(GlbPrim(ni, meshI, pi, if (prims.size > 1) "${meshName}_$pi" else meshName, p["extras"], material, pos, nrm, UV, C, index,
                    skin?.let { s -> (s["joints"] as List<Any?>).map { j -> (nodes[int(j)!!]["name"] as? String)?.takeIf { it.isNotEmpty() } ?: "joint${int(j)}" } },
                    jIdx, jW, if (pj >= 0) (nodes[pj]["name"] as? String)?.takeIf { it.isNotEmpty() } else null, ancestors))
            }
        }
        return out
    }

    /** an embedded image's bytes and MIME type */
    fun image(g: GlbFile, i: Int): GlbImage {
        val im = (g.json["images"] as List<Map<String, Any?>>)[i]
        val bv = int(im["bufferView"])
        if (bv != null) {
            val v = (g.json["bufferViews"] as List<Map<String, Any?>>)[bv]; val b = g.buffers[int(v["buffer"]) ?: 0]; val off = int(v["byteOffset"]) ?: 0
            return GlbImage(b.copyOfRange(off, off + int(v["byteLength"])!!), (im["mimeType"] as? String)?.takeIf { it.isNotEmpty() } ?: "image/png", (im["name"] as? String)?.takeIf { it.isNotEmpty() } ?: "image$i")
        }
        val m = Regex("^data:([^;]*);base64,(.*)$").find((im["uri"] as? String) ?: "") ?: throw IllegalArgumentException("gambar glTF berupa file terpisah: ekspor sebagai .glb")
        return GlbImage(Base64.getDecoder().decode(m.groupValues[2]), m.groupValues[1], (im["name"] as? String)?.takeIf { it.isNotEmpty() } ?: "image$i")
    }

    /** the file's unit to centimetres: 100 for metres; the studio's own exports say so */
    fun unit(g: GlbFile): Double = (((g.json["asset"] as? Map<String, Any?>)?.get("extras") as? Map<String, Any?>)?.get("sb3u") as? Map<String, Any?>)?.let { num(it["unit"])?.takeIf { u -> u != 0.0 } } ?: 100.0
}
