// GX material state of an MDL0 material (port of gx.js): TEV stages, TEV registers and konst colours, alpha compare,
// blend and z mode, texture coordinate generators, light channels, texture SRTs; a GLSL body for the viewer
// (tevFragment) and a CPU evaluation for the texture sweep (evalTev).
package io.github.dezer04.sb3umodstudio.core

import java.math.BigDecimal
import java.math.RoundingMode

class TevOp(val d: Int, val c: Int, val b: Int, val a: Int, val bias: Int, val sub: Int, val clamp: Int, val scale: Int, val dest: Int) : JsonValue {
    override fun toJson() = jo("d" to d, "c" to c, "b" to b, "a" to a, "bias" to bias, "sub" to sub, "clamp" to clamp, "scale" to scale, "dest" to dest)
}
class TevStage(val color: TevOp, val alpha: TevOp, val map: Int, val coord: Int, val tex: Int, val chan: Int, val kc: Int, val ka: Int) : JsonValue {
    override fun toJson() = jo("color" to color, "alpha" to alpha, "map" to map, "coord" to coord, "tex" to tex, "chan" to chan, "kc" to kc, "ka" to ka)
}
class TexGen(val src: Int, val type: Int, val proj: Int) : JsonValue { override fun toJson() = jo("src" to src, "type" to type, "proj" to proj) }
class LightChan(val mat: DoubleArray, val amb: DoubleArray, val ctrlC: Long, val ctrlA: Long) : JsonValue {
    override fun toJson() = jo("mat" to mat, "amb" to amb, "ctrlC" to ctrlC, "ctrlA" to ctrlA)
}
class AlphaCmp(val ref0: Double, val ref1: Double, val comp0: Int, val comp1: Int, val op: Int, val set: Boolean) : JsonValue {
    override fun toJson() = jo("ref0" to ref0, "ref1" to ref1, "comp0" to comp0, "comp1" to comp1, "op" to op, "set" to set)
}
class BlendMode(val enable: Int, val dst: Int, val src: Int, val sub: Int, val set: Boolean) : JsonValue {
    override fun toJson() = jo("enable" to enable, "dst" to dst, "src" to src, "sub" to sub, "set" to set)
}
class ZMode(val enable: Int, val func: Int, val update: Int, val set: Boolean) : JsonValue {
    override fun toJson() = jo("enable" to enable, "func" to func, "update" to update, "set" to set)
}

class GxState(
    val stages: List<TevStage>, val reg: Array<DoubleArray>, val konst: Array<DoubleArray>, val texgens: List<TexGen>,
    val chans: List<LightChan>, val srt: List<FloatArray>, val alphaCmp: AlphaCmp, val blend: BlendMode, val zmode: ZMode,
) : JsonValue {
    override fun toJson() = jo("stages" to stages, "reg" to reg.toList(), "konst" to konst.toList(), "texgens" to texgens, "chans" to chans,
        "srt" to srt, "alphaCmp" to alphaCmp, "blend" to blend, "zmode" to zmode)
}

object Gx {
    private fun commands(d: ByteArray, p0: Int, end: Int, regs: MutableList<IntArray>, xf: MutableMap<Int, Long>) {
        var p = p0
        var mask = 0xFFFFFF
        while (p < end) {
            when (d.u8(p)) {
                0x61 -> {
                    val reg = d.u8(p + 1); val v = (d.u8(p + 2) shl 16) or (d.u8(p + 3) shl 8) or d.u8(p + 4)
                    if (reg == 0xFE) mask = v else { regs.add(intArrayOf(reg, v, mask)); mask = 0xFFFFFF }
                    p += 5
                }
                0x10 -> {
                    val n = d.be16(p + 1) + 1; val addr = d.be16(p + 3)
                    for (k in 0 until n) xf[addr + k] = d.be32(p + 5 + 4 * k)
                    p += 5 + 4 * n
                }
                else -> p++
            }
        }
    }

    private fun s11(v: Int) = ((v and 0x7FF) shl 21) shr 21

    /** the material's GX state (material at `mo`), or null when it has no shader */
    fun parse(d: ByteArray, mo: Int): GxState? {
        val size = d.s32(mo); val nTev = d.u8(mo + 0x16); val nTexgen = d.u8(mo + 0x14)
        val so = mo + d.s32(mo + 0x28)
        if (so == mo || nTev == 0) return null
        val bp = ArrayList<IntArray>(); val xf = HashMap<Int, Long>()
        commands(d, mo + d.s32(mo + 0x3C), mo + size, bp, xf)
        commands(d, so + 0x20, so + d.s32(so), bp, xf)
        val R = LinkedHashMap<Int, Int>()
        val reg = Array(4) { doubleArrayOf(0.0, 0.0, 0.0, 1.0) }; val konst = Array(4) { doubleArrayOf(1.0, 1.0, 1.0, 1.0) }
        for ((r, v, m) in bp) {
            val old = R[r] ?: 0
            val vv = (old and m.inv()) or (v and m)
            R[r] = vv
            if (r in 0xE0..0xE7) {
                val n = (r - 0xE0) shr 1; val k = (vv shr 23) and 1; val t = if (k != 0) konst else reg
                fun sc(x: Int) = (if (k != 0) (x and 0xFF) else s11(x)) / 255.0
                if (r and 1 == 0) { t[n][0] = sc(vv); t[n][3] = sc(vv shr 12) } else { t[n][2] = sc(vv); t[n][1] = sc(vv shr 12) }
            }
        }
        fun g(k: Int) = R[k] ?: 0
        val stages = (0 until nTev).map { i ->
            val c = g(0xC0 + 2 * i); val a = g(0xC1 + 2 * i); val o = (g(0x28 + (i shr 1)) shr (12 * (i and 1))) and 0xFFF; val ks = g(0xF6 + (i shr 1))
            TevStage(
                TevOp(c and 15, (c shr 4) and 15, (c shr 8) and 15, (c shr 12) and 15, (c shr 16) and 3, (c shr 18) and 1, (c shr 19) and 1, (c shr 20) and 3, (c shr 22) and 3),
                TevOp((a shr 4) and 7, (a shr 7) and 7, (a shr 10) and 7, (a shr 13) and 7, (a shr 16) and 3, (a shr 18) and 1, (a shr 19) and 1, (a shr 20) and 3, (a shr 22) and 3),
                o and 7, (o shr 3) and 7, (o shr 6) and 1, (o shr 7) and 7,
                (ks shr (if (i and 1 != 0) 14 else 4)) and 31, (ks shr (if (i and 1 != 0) 19 else 9)) and 31,
            )
        }
        val ac = g(0xF3); val bl = g(0x41); val zm = g(0x40)
        val texgens = (0 until nTexgen).map { i ->
            val v = (xf[0x1040 + i] ?: 0L).toInt()
            TexGen((v shr 7) and 31, (v shr 4) and 7, (v shr 1) and 1)
        }
        val chans = (0..1).map { k ->
            val o = mo + 0x3F0 + 0x14 * k
            fun col(q: Int) = doubleArrayOf(d.u8(q) / 255.0, d.u8(q + 1) / 255.0, d.u8(q + 2) / 255.0, d.u8(q + 3) / 255.0)
            LightChan(col(o + 4), col(o + 8), d.be32(o + 12), d.be32(o + 16))
        }
        val srt = (0 until 8).map { k -> val o = mo + 0x1B0 + 0x14 * k; floatArrayOf(d.f32(o), d.f32(o + 4), d.f32(o + 8), d.f32(o + 12), d.f32(o + 16)) }
        return GxState(stages, reg, konst, texgens, chans, srt,
            AlphaCmp((ac and 255) / 255.0, ((ac shr 8) and 255) / 255.0, (ac shr 16) and 7, (ac shr 19) and 7, (ac shr 22) and 3, R.containsKey(0xF3)),
            BlendMode(bl and 1, (bl shr 5) and 7, (bl shr 8) and 7, (bl shr 11) and 1, R.containsKey(0x41)),
            ZMode(zm and 1, (zm shr 1) and 7, (zm shr 4) and 1, R.containsKey(0x40)))
    }

    /**
     * The TEV stage that puts the colour texture into the output, or -1 (gx.js colourStage): a stage that samples a
     * texture by its UVs (texgen from TEX0..7) in its colour combiner, lit (texture x light) first. A mask is skipped:
     * a texture whose result the next stage reading it only keeps multiplied by another texture, like the _MM of the
     * game's METAL / ALPHA materials (the colour is their _BM, _MM shapes the sphere-map shine).
     */
    fun colourStage(gx: GxState?): Int {
        if (gx == null) return -1
        val S = gx.stages; val ZERO = 15; val TEX = 8
        fun byUV(st: TevStage): Boolean { val tg = gx.texgens.getOrNull(st.coord); return st.tex != 0 && (tg == null || tg.src in 5..12) }
        fun usesTex(c: TevOp) = TEX in intArrayOf(c.a, c.b, c.c, c.d)
        fun lit(c: TevOp) = intArrayOf(c.a, c.b, c.c, c.d).any { it == 10 || it == 11 }
        fun mask(i: Int): Boolean {
            val r = 2 * S[i].color.dest
            for (j in i + 1 until S.size) {
                val c = S[j].color; val f = intArrayOf(c.a, c.b, c.c)
                if (r !in f && c.d != r) { if (c.dest == S[i].color.dest) return true; continue }
                return c.d != r && c.a == ZERO && S[j].tex != 0 && ((c.b == r && c.c == TEX) || (c.b == TEX && c.c == r))
            }
            return false
        }
        val cand = S.indices.filter { byUV(S[it]) && usesTex(S[it].color) && !mask(it) }
        return cand.firstOrNull { lit(S[it].color) } ?: cand.firstOrNull() ?: -1
    }

    // -------------------------------------------------------------------------------------------- GLSL
    private val KC = arrayOf("1.0", "0.875", "0.75", "0.625", "0.5", "0.375", "0.25", "0.125")
    private fun kcol(sel: Int): String = when {
        sel < 8 -> "vec3(${KC[sel]})"
        sel in 12..15 -> "k${sel - 12}.rgb"
        sel >= 16 -> "vec3(k${(sel - 16) and 3}.${"rgba"[(sel - 16) shr 2]})"
        else -> "vec3(1.0)"
    }
    private fun kalpha(sel: Int): String = when {
        sel < 8 -> KC[sel]
        sel >= 16 -> "k${(sel - 16) and 3}.${"rgba"[(sel - 16) shr 2]}"
        else -> "1.0"
    }
    private val CIN = arrayOf("cprev", "vec3(aprev)", "c0", "vec3(a0)", "c1", "vec3(a1)", "c2", "vec3(a2)", "tex.rgb", "vec3(tex.a)", "ras.rgb", "vec3(ras.a)", "vec3(1.0)", "vec3(0.5)", "kc", "vec3(0.0)")
    private val AIN = arrayOf("aprev", "a0", "a1", "a2", "tex.a", "ras.a", "ka", "0.0")
    private val CDEST = arrayOf("cprev", "c0", "c1", "c2"); private val ADEST = arrayOf("aprev", "a0", "a1", "a2")
    private val SCALE = arrayOf("1.0", "2.0", "4.0", "0.5"); private val BIAS = arrayOf("0.0", "0.5", "-0.5", "0.0")
    private val CMP = arrayOf("false", "A < R", "A == R", "A <= R", "A > R", "A != R", "A >= R", "true")

    /** JS: Number.isInteger(v) ? v.toFixed(1) : String(+v.toFixed(5)) */
    fun f(v: Double): String {
        if (v == Math.floor(v) && !v.isInfinite()) return BigDecimal(if (v == 0.0) 0.0 else v).setScale(1, RoundingMode.HALF_UP).toPlainString()
        val r = BigDecimal(v).setScale(5, RoundingMode.HALF_UP).toDouble()
        return jsNum(if (r == 0.0) 0.0 else r)
    }
    private fun vec4(c: DoubleArray) = "vec4(" + c.joinToString(", ") { f(it) } + ")"

    /** GLSL body computing `vec4 tevOut` from samplers tMap0..7, texcoords, `ras0` / `ras1` and the material state */
    fun tevFragment(gx: GxState): String {
        val L = ArrayList<String>()
        val r = gx.reg; val k = gx.konst
        L.add("vec3 cprev = ${vec4(r[0])}.rgb; float aprev = ${f(r[0][3])};")
        for (i in 1 until 4) L.add("vec3 c${i - 1} = ${vec4(r[i])}.rgb; float a${i - 1} = ${f(r[i][3])};")
        for (i in 0 until 4) L.add("vec4 k$i = ${vec4(k[i])};")
        L.add("vec4 tex; vec4 ras; vec3 kc; float ka;")
        gx.stages.forEachIndexed { i, s ->
            L.add("// stage $i")
            L.add(if (s.tex != 0) "tex = texture2D(tMap${s.map}, texcoord${s.coord});" else "tex = vec4(1.0);")
            L.add("ras = ${if (s.chan == 0) "ras0" else if (s.chan == 1) "ras1" else "vec4(0.0)"};")
            L.add("kc = ${kcol(s.kc)}; ka = ${kalpha(s.ka)};")
            val c = s.color; val a = s.alpha
            fun cl(x: String, on: Int) = if (on != 0) "clamp($x, 0.0, 1.0)" else "clamp($x, -4.0, 4.0)"
            fun sat(x: String) = "clamp($x, 0.0, 1.0)"
            val cexpr = "(${CIN[c.d]} ${if (c.sub != 0) "-" else "+"} mix(${sat(CIN[c.a])}, ${sat(CIN[c.b])}, ${sat(CIN[c.c])}) + vec3(${BIAS[c.bias]})) * ${SCALE[c.scale]}"
            val aexpr = "(${AIN[a.d]} ${if (a.sub != 0) "-" else "+"} mix(${sat(AIN[a.a])}, ${sat(AIN[a.b])}, ${sat(AIN[a.c])}) + ${BIAS[a.bias]}) * ${SCALE[a.scale]}"
            L.add("{ vec3 _c = ${cl(cexpr, c.clamp)}; float _a = ${cl(aexpr, a.clamp)}; ${CDEST[c.dest]} = _c; ${ADEST[a.dest]} = _a; }")
        }
        L.add("vec4 tevOut = vec4(cprev, aprev);")
        val ac = gx.alphaCmp
        if (ac.set && !(ac.comp0 == 7 && ac.comp1 == 7)) {
            fun one(comp: Int, ref: Double) = CMP[comp].replace("A", "tevOut.a").replace("R", f(ref))
            val op = arrayOf("&&", "||", "!=", "==")[ac.op]
            L.add("if (!((${one(ac.comp0, ac.ref0)}) $op (${one(ac.comp1, ac.ref1)}))) discard;")
        }
        return L.joinToString("\n  ")
    }

    /** CPU evaluation of the TEV: sample(map, coord) -> rgba, ras0 -> rgba */
    fun evalTev(gx: GxState, sample: (Int, Int) -> DoubleArray, ras0: DoubleArray = doubleArrayOf(1.0, 1.0, 1.0, 0.0)): DoubleArray {
        val C = arrayOf(gx.reg[0].copyOf(3), gx.reg[1].copyOf(3), gx.reg[2].copyOf(3), gx.reg[3].copyOf(3))   // cprev, c0, c1, c2
        val A = doubleArrayOf(gx.reg[0][3], gx.reg[1][3], gx.reg[2][3], gx.reg[3][3])
        fun sat(v: Double) = minOf(1.0, maxOf(0.0, v))
        val KV = doubleArrayOf(1.0, 0.875, 0.75, 0.625, 0.5, 0.375, 0.25, 0.125)
        val sc = doubleArrayOf(1.0, 2.0, 4.0, 0.5); val bi = doubleArrayOf(0.0, 0.5, -0.5, 0.0)
        for (s in gx.stages) {
            val tex = if (s.tex != 0) sample(s.map, s.coord) else doubleArrayOf(1.0, 1.0, 1.0, 1.0)
            val ras = if (s.chan == 0) ras0 else doubleArrayOf(0.0, 0.0, 0.0, 0.0)
            val kc = when {
                s.kc < 8 -> doubleArrayOf(KV[s.kc], KV[s.kc], KV[s.kc])
                s.kc <= 15 -> gx.konst.getOrNull(s.kc - 12)?.copyOf(3) ?: throw IllegalStateException("konst colour ${s.kc}")   // as the JS (TypeError)
                else -> { val v = gx.konst[(s.kc - 16) and 3][(s.kc - 16) shr 2]; doubleArrayOf(v, v, v) }
            }
            val ka = if (s.ka < 8) KV[s.ka] else if (s.ka >= 16) gx.konst[(s.ka - 16) and 3][(s.ka - 16) shr 2] else 1.0
            fun cin(j: Int): DoubleArray = when (j) {
                0 -> C[0]; 1 -> doubleArrayOf(A[0], A[0], A[0]); 2 -> C[1]; 3 -> doubleArrayOf(A[1], A[1], A[1])
                4 -> C[2]; 5 -> doubleArrayOf(A[2], A[2], A[2]); 6 -> C[3]; 7 -> doubleArrayOf(A[3], A[3], A[3])
                8 -> tex.copyOf(3); 9 -> doubleArrayOf(tex[3], tex[3], tex[3]); 10 -> ras.copyOf(3); 11 -> doubleArrayOf(ras[3], ras[3], ras[3])
                12 -> doubleArrayOf(1.0, 1.0, 1.0); 13 -> doubleArrayOf(0.5, 0.5, 0.5); 14 -> kc; else -> doubleArrayOf(0.0, 0.0, 0.0)
            }
            fun ain(j: Int): Double = when (j) { 0 -> A[0]; 1 -> A[1]; 2 -> A[2]; 3 -> A[3]; 4 -> tex[3]; 5 -> ras[3]; 6 -> ka; else -> 0.0 }
            val c = s.color; val a = s.alpha
            val outc = DoubleArray(3) { q ->
                val m = sat(cin(c.a)[q]) * (1 - sat(cin(c.c)[q])) + sat(cin(c.b)[q]) * sat(cin(c.c)[q])
                val v = (cin(c.d)[q] + (if (c.sub != 0) -m else m) + bi[c.bias]) * sc[c.scale]
                if (c.clamp != 0) sat(v) else maxOf(-4.0, minOf(4.0, v))
            }
            val m = sat(ain(a.a)) * (1 - sat(ain(a.c))) + sat(ain(a.b)) * sat(ain(a.c))
            var va = (ain(a.d) + (if (a.sub != 0) -m else m) + bi[a.bias]) * sc[a.scale]
            va = if (a.clamp != 0) sat(va) else maxOf(-4.0, minOf(4.0, va))
            C[c.dest] = outc
            A[a.dest] = va
        }
        return doubleArrayOf(C[0][0], C[0][1], C[0][2], A[0])
    }
}
