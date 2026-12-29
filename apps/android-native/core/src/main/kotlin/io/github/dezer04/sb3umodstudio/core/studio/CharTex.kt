// The Karakter section's texture tools without the UI (studio.js): the selected texture, its region mask (whole /
// picked material / UV islands / similar colour), the recolour, a new picture (import, resize), revert, a part's own
// texture (split), the UV guide's lines. Every change goes through Studio.record (one undo step).
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.Arc
import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.Fmt
import io.github.dezer04.sb3umodstudio.core.Member
import io.github.dezer04.sb3umodstudio.core.Mdl0Edit
import io.github.dezer04.sb3umodstudio.core.Paint
import io.github.dezer04.sb3umodstudio.core.RecolourParams
import io.github.dezer04.sb3umodstudio.core.Tex
import io.github.dezer04.sb3umodstudio.core.TexInfo
import io.github.dezer04.sb3umodstudio.core.gl.Hit
import java.util.Locale

/** the slider values of "Ubah warna" (hue -180..180, sat / val 0..200 %) */
data class Recolour(val hue: Int = 0, val sat: Int = 100, val v: Int = 100, val colorize: Boolean = false) {
    val params: RecolourParams get() = RecolourParams(hue.toDouble(), sat / 100.0, v / 100.0, colorize, (((hue % 360) + 360) % 360).toDouble())
    val note: String get() = "warna: hue $hue°, sat $sat%, terang $v%"
    val neutral: Boolean get() = hue == 0 && sat == 100 && v == 100 && !colorize
}

/** "Bagian": all / mat / island / colour */
enum class Region(val label: String, val hint: String) {
    ALL("Seluruh tekstur", ""), MAT("Material yang dipilih (ketuk model)", "Ketuk bagian model"),
    ISLAND("Pulau UV (ketuk model, bisa beberapa)", "Ketuk bagian model (ketuk lagi untuk melepas)"), COLOUR("Warna mirip (ketuk model)", "Ketuk warna di model")
}

/** the selected texture (S.tex) */
class TexSel(val ref: TexRef, var member: Member, var info: TexInfo, var w: Int, var h: Int, var orig: ByteArray) {
    val islands = LinkedHashSet<String>()            // "draw:island"
    var pickDraw: Int = -1
    var pickColour: IntArray? = null
    var mask: ByteArray? = null
    var regionInfo = "Seluruh tekstur."
    /** "512×512 CMPR · 8 mip · pl000_model.arc" */
    val header: String get() = "$w×$h ${Fmt.NAME[info.fmt] ?: ""} · ${info.mips} mip · ${ref.path!!.substringAfterLast('/')}"
    val isPalette: Boolean get() = Fmt.isPalette(info.fmt)
}

object CharTex {
    fun select(s: Studio, ref: TexRef): TexSel {
        val arc = s.getArc(ref.path!!); val m = arc.get(ref.full, ArcTypes.TEX) ?: throw IllegalArgumentException("Member tidak ditemukan: ${ref.full}")
        val t = Tex.parse(m.data); val L = t.levels[0]; val p = arc.get(ref.full, ArcTypes.PLT)
        return TexSel(ref, m, t, L.w, L.h, Tex.rgba(m.data, p?.data).rgba)
    }
    fun isEdited(s: Studio, r: TexRef) = r.path != null && s.notes[r.path]?.containsKey(Studio.key(r.full, ArcTypes.TEX)) == true

    // -------------------------------------------------------------------------------------------- region masks
    /** updateMask: the mask of the selected texture for a region mode (null = whole texture) */
    fun updateMask(T: TexSel, mode: Region, model: OpenedModel, tol: Int) {
        val w = T.w; val h = T.h
        var mask: ByteArray? = null; var info = "Seluruh tekstur."
        val draws = model.drawsUsing(T.ref.name)
        when (mode) {
            Region.MAT -> if (T.pickDraw >= 0) {
                val d = model.draws[T.pickDraw]
                mask = Paint.dilate(Paint.rasterUV(ByteArray(w * h), w, h, Paint.uvTris(d.obj.geometry)), w, h, 2)
                info = "Material: " + d.mat.name
            } else { mask = ByteArray(w * h); info = "Belum ada bagian yang dipilih." }
            Region.ISLAND -> {
                mask = ByteArray(w * h); var n = 0
                for (d in draws) {
                    val g = d.obj.geometry
                    if (g.uv == null) continue
                    val ids = islandsOf(d)
                    val mine = T.islands.filter { it.startsWith("${d.index}:") }.map { it.substringAfter(':').toInt() }.toSet()
                    if (mine.isNotEmpty()) { Paint.rasterUV(mask, w, h, Paint.uvTris(g, ids, mine)); n += mine.size }
                }
                mask = Paint.dilate(mask, w, h, 2)
                info = if (n > 0) "$n pulau UV dipilih." else "Belum ada pulau yang dipilih."
            }
            Region.COLOUR -> {
                val c = T.pickColour
                if (c != null) {
                    val used = ByteArray(w * h)
                    for (d in draws) if (d.obj.geometry.uv != null) Paint.rasterUV(used, w, h, Paint.uvTris(d.obj.geometry))
                    mask = Paint.dilate(Paint.colourMask(T.orig, w, h, c, tol.toDouble(), Paint.dilate(used, w, h, 2)), w, h, 1)
                    info = "Warna rgb(${c.joinToString(", ")})."
                } else { mask = ByteArray(w * h); info = "Belum ada warna yang dipilih." }
            }
            Region.ALL -> {}
        }
        T.mask = mask; T.regionInfo = info
    }
    private val islandCache = java.util.WeakHashMap<ViewDraw, IntArray>()
    fun islandsOf(d: ViewDraw): IntArray = synchronized(islandCache) { islandCache.getOrPut(d) { Paint.uvIslands(d.obj.geometry.index, d.obj.geometry.uvi) } }

    /** a tap on the model in a region mode (onPick after the texture is the part's): updates the picks; false = nothing */
    fun pick(T: TexSel, mode: Region, model: OpenedModel, hit: Hit): Boolean {
        val d = model.draws.getOrNull(hit.draw) ?: return false
        when (mode) {
            Region.ALL -> return false
            Region.MAT -> T.pickDraw = d.index
            Region.ISLAND -> {
                val ids = islandsOf(d)
                val k = "${d.index}:${ids[hit.face]}"
                if (!T.islands.remove(k)) T.islands.add(k)
                T.pickDraw = d.index
            }
            Region.COLOUR -> {
                if (d.obj.geometry.uv == null) return false
                val u = ((hit.u % 1) + 1) % 1; val v = ((hit.v % 1) + 1) % 1
                val px = minOf(T.w - 1, Math.floor(u * T.w).toInt()); val py = minOf(T.h - 1, Math.floor(v * T.h).toInt()); val o = (py * T.w + px) * 4
                T.pickColour = intArrayOf(T.orig[o].toInt() and 255, T.orig[o + 1].toInt() and 255, T.orig[o + 2].toInt() and 255)
            }
        }
        return true
    }
    fun clearPicks(T: TexSel) { T.islands.clear(); T.pickDraw = -1; T.pickColour = null }

    /** the preview picture of the sliders */
    fun preview(T: TexSel, r: Recolour): ByteArray = Paint.recolour(T.orig, T.mask, r.params)

    // -------------------------------------------------------------------------------------------- commits
    /** Terapkan: a palette texture recoloured as a whole changes its palette exactly; else the picture is re-encoded */
    fun applyRecolour(s: Studio, T: TexSel, r: Recolour, mode: Region, onLevel: ((Int, Int) -> Unit)? = null): String {
        val work = Paint.recolour(T.orig, T.mask, r.params)
        val pal = if (T.isPalette && mode == Region.ALL) s.getArc(T.ref.path!!).get(T.ref.full, ArcTypes.PLT) else null
        return if (pal != null) commit(s, T, work, T.w, T.h, r.note + " (palet)", Tex.recolourPalette(pal.data) { img, _, _ -> Paint.recolour(img, null, r.params) }, onLevel)
        else commit(s, T, work, T.w, T.h, r.note, null, onLevel)
    }

    /**
     * commitTexture: put a new picture into the selected texture (and keep it for the HD pack). Palette textures keep
     * their format: `palette` = new PLT bytes only (an exact recolour), else a new palette for the picture. Returns the
     * label ("<tex>: <note>") for the toast.
     */
    fun commit(s: Studio, T: TexSel, rgba: ByteArray, w: Int, h: Int, note: String, palette: ByteArray? = null, onLevel: ((Int, Int) -> Unit)? = null): String {
        val path = T.ref.path!!; val full = T.ref.full; val key = "$path|$full"
        s.record("${T.ref.name}: $note") {
            val pltM = s.getArc(path).get(full, ArcTypes.PLT)
            val ot = Tex.parse((s.origArc(path).get(full, ArcTypes.TEX) ?: T.member).data)      // an added texture has no original
            if (T.isPalette && pltM != null) {
                val r = if (palette != null) Tex.TexPlt(ByteArray(0), palette) else Tex.retexturePalette(T.member.data, pltM.data, rgba, w, h, onLevel)
                if (palette == null) s.setMember(path, full, ArcTypes.TEX, r.tex, "${T.ref.name}: $note")
                s.setMember(path, full, ArcTypes.PLT, r.plt, "${T.ref.name} (palet): $note")
                val shown = Tex.rgba(s.getArc(path).get(full, ArcTypes.TEX)!!.data, r.plt)
                s.hd[key] = if (palette != null) HdPic(path, full, shown.rgba, shown.w, shown.h, ot.width, ot.height, note, true)
                else HdPic(path, full, rgba, w, h, ot.width, ot.height, note, true)
            } else {
                val data = Tex.retexture(T.member.data, rgba, w, h, onLevel)
                s.hd[key] = HdPic(path, full, rgba, w, h, ot.width, ot.height, note, true)
                s.setMember(path, full, ArcTypes.TEX, data, "${T.ref.name}: $note")
            }
        }
        refresh(s, T)
        return "${T.ref.name}: $note"
    }
    /** the selection after a commit / undo: the member as it is now */
    fun refresh(s: Studio, T: TexSel) {
        val arc = s.getArc(T.ref.path!!)
        T.member = arc.get(T.ref.full, ArcTypes.TEX) ?: return
        T.info = Tex.parse(T.member.data)
        val L = T.info.levels[0]
        T.orig = Tex.rgba(T.member.data, arc.get(T.ref.full, ArcTypes.PLT)?.data).rgba
        if (T.mask != null && T.mask!!.size != L.w * L.h) T.mask = null
        T.w = L.w; T.h = L.h
    }

    /** Kembalikan: the texture back to the game's */
    fun revert(s: Studio, T: TexSel): Boolean {
        val orig = s.origArc(T.ref.path!!).get(T.ref.full, ArcTypes.TEX) ?: return false
        s.record("${T.ref.name}: dikembalikan") {
            s.hd.remove("${T.ref.path}|${T.ref.full}")
            s.setMember(T.ref.path, T.ref.full, ArcTypes.TEX, orig.data, "")
            s.pruneEdits(T.ref.path)
        }
        return true
    }

    // -------------------------------------------------------------------------------------------- size
    /** texture bytes with its mips */
    fun texBytes(fmt: Int, w: Int, h: Int, mips: Int): Int { var n = 0; for (i in 0 until mips) n += Tex.levelSize(fmt, maxOf(1, w shr i), maxOf(1, h shr i)); return n }
    /** fillSizes: the sizes a texture can take (32..1024, its aspect, powers of two) */
    fun sizes(T: TexSel): List<Pair<Int, Int>> {
        val ratio = T.info.width.toDouble() / T.info.height
        val out = ArrayList<Pair<Int, Int>>()
        var w = 32
        while (w <= 1024) { val h = Math.round(w / ratio).toInt(); if (h in 8..1024 && (h and (h - 1)) == 0) out.add(w to h); w *= 2 }
        return out
    }
    /** sizeInfo */
    fun sizeInfo(T: TexSel, model: OpenedModel, w: Int, h: Int): String {
        val fmt = if (T.isPalette) 14 else T.info.fmt
        val mips = maxOf(1, minOf(T.info.mips, 1 + floorLog2(minOf(w, h))))
        val now = texBytes(T.info.fmt, T.info.width, T.info.height, T.info.mips); val then = texBytes(fmt, w, h, mips)
        var total = 0L
        for (r in model.refs) r.info?.let { i -> total += i.levels.sumOf { it.size } }
        total += then - now
        return "${fx(then / 1024.0, 0)} KB dengan mip (sekarang ${fx(now / 1024.0, 0)} KB); semua tekstur model ini ±${fx(total / 1048576.0, 2)} MB." +
            if (then > now) " Wii asli punya memori terbatas: tekstur besar bisa membuat game kehabisan memori di stage ramai. Uji di Wii asli bila bisa." else ""
    }
    private fun floorLog2(v: Int) = 31 - Integer.numberOfLeadingZeros(v)
    fun fx(v: Double, d: Int): String = String.format(Locale.ROOT, "%.${d}f", v)

    // -------------------------------------------------------------------------------------------- split
    class SplitDone(val newTex: String, val info: String, val toast: String)
    /**
     * Pisahkan bagian / pulau UV: the picked part (or its picked islands) gets a material and a texture of its own
     * (`<tex>_p<k>`, CMPR, its first picture taken from the old texture). Throws with the studio's messages.
     */
    fun split(s: Studio, model: OpenedModel, T: TexSel, mode: Region, size: Int, fill: Boolean): SplitDone {
        if (T.pickDraw < 0 || mode !in listOf(Region.MAT, Region.ISLAND) || (mode == Region.ISLAND && T.islands.isEmpty()))
            throw IllegalArgumentException("Pilih \"Material yang dipilih\" atau \"Pulau UV\", lalu ketuk bagian di model dulu.")
        val d = model.draws[T.pickDraw]; val o = d.obj
        val islandIds = if (mode == Region.ISLAND) T.islands.filter { it.startsWith("${d.index}:") }.map { it.substringAfter(':').toInt() } else null
        if (islandIds != null && islandIds.isEmpty()) throw IllegalArgumentException("Pulau yang dipilih ada di bagian lain: ketuk pulau di satu bagian saja.")
        val arc = s.getArc(model.path); val rm = arc.get(model.rmd, ArcTypes.RMD)!!
        val dir = model.rmd.substring(0, model.rmd.lastIndexOf('\\') + 1)
        var k = o.index; var newTex: String
        do { newTex = "${T.ref.name}_p${k++}" } while (arc.get(dir + newTex, ArcTypes.TEX) != null || newTex.length > 40)
        val r = if (islandIds != null) {
            val ids = islandsOf(d); val tris = ArrayList<Int>()
            for (t in ids.indices) if (ids[t] in islandIds) tris.add(t)
            Mdl0Edit.splitIslands(rm.data, o.index, tris, T.ref.name, newTex, dir + newTex)
        } else Mdl0Edit.splitPart(rm.data, o.index, T.ref.name, newTex, dir + newTex, fill)
        // its first picture: the old texture (the part's UV box of it when the UVs are stretched)
        val box = if (fill) (r.uvBox ?: doubleArrayOf(0.0, 0.0, 1.0, 1.0)) else doubleArrayOf(0.0, 0.0, 1.0, 1.0)
        val u0 = box[0]; val v0 = box[1]; val u1 = box[2]; val v1 = box[3]
        val h = maxOf(8, Math.round(size * (if (fill) 1.0 else T.h.toDouble() / T.w)).toInt())
        val img = ByteArray(size * h * 4)
        for (y in 0 until h) for (x in 0 until size) {
            val u = u0 + (x + 0.5) / size * (u1 - u0); val v = v0 + (y + 0.5) / h * (v1 - v0)
            val sx = minOf(T.w - 1, Math.floor((((u % 1) + 1) % 1) * T.w).toInt()); val sy = minOf(T.h - 1, Math.floor((((v % 1) + 1) % 1) * T.h).toInt())
            System.arraycopy(T.orig, (sy * T.w + sx) * 4, img, (y * size + x) * 4, 4)
        }
        val mips = maxOf(1, minOf(T.info.mips, 1 + floorLog2(minOf(size, h))))
        val tex = Tex.build(newTex, 14, size, h, mips, Tex.encodeMips(img, size, h, 14, mips))
        val what = if (islandIds != null) "${islandIds.size} pulau UV dari ${o.name}" else o.name
        s.record("Tekstur sendiri: $what → $newTex") {
            // into the edited ARC: the model patched, the texture added after the old one
            val ea = s.edits.getOrPut(model.path) { s.origArc(model.path) }; val was = ea.snapshot()
            ea.get(model.rmd, ArcTypes.RMD)!!.setData(r.data)
            val at = ea.find(T.ref.full, ArcTypes.TEX)
            ea.members.add(if (at >= 0) at + 1 else ea.members.size, Member(dir + newTex, ArcTypes.TEX, 2, data = tex))
            val n = s.notes.getOrPut(model.path) { LinkedHashMap() }
            n[Studio.key(model.rmd, ArcTypes.RMD)] = "$what: material ${r.material}"
            n[Studio.key(dir + newTex, ArcTypes.TEX)] = "tekstur baru $newTex $size×$h" + if (fill) " (UV direntangkan)" else ""
            s.hd["${model.path}|$dir$newTex"] = HdPic(model.path, dir + newTex, img, size, h, size, h, "tekstur baru", inMember = false, added = true)
            s.follow(model.path, was, "$what: material ${r.material}")
        }
        return SplitDone(newTex, "$what sekarang memakai $newTex ($size×$h, material ${r.material}). Tekstur baru ikut sebagai member \"add\"; " +
            "model yang punya salinan di ARC musuh/demo ikut mendapatkannya saat ekspor.", "$what → $newTex")
    }

    /** the UV guide: line segments (x0, y0, x1, y1 in texture pixels) of the picked part, or of every part using the texture */
    fun uvGuide(T: TexSel, model: OpenedModel): FloatArray {
        val draws = if (T.pickDraw >= 0) listOf(model.draws[T.pickDraw]) else model.drawsUsing(T.ref.name)
        val out = ArrayList<Float>()
        for (d in draws) {
            val g = d.obj.geometry; val uv = g.uv ?: continue
            var t = 0
            while (t + 2 < g.index.size) {
                for (k in 0 until 3) {
                    val a = g.index[t + k]; val b = g.index[t + (k + 1) % 3]
                    out.add(wrap(uv[a * 2]) * T.w); out.add(wrap(uv[a * 2 + 1]) * T.h); out.add(wrap(uv[b * 2]) * T.w); out.add(wrap(uv[b * 2 + 1]) * T.h)
                }
                t += 3
            }
        }
        return out.toFloatArray()
    }
    private fun wrap(v: Float) = ((v % 1) + 1) % 1

    // -------------------------------------------------------------------------------------------- weapon swap
    /** wepPlan: Cek (the report) */
    fun swapPlan(s: Studio, pl: String, src: String, dst: String): io.github.dezer04.sb3umodstudio.core.Weapons.SwapPlan {
        val def = "nativeWii/rom/player/$pl/${pl}_def.arc"
        return io.github.dezer04.sb3umodstudio.core.Weapons.planSwap(pl, s.getArc(src), s.origArc(dst), src, dst, if (s.game.has(def)) s.getArc(def) else null)
    }
    /** Tukar: the slot's ARC becomes the plan's; returns the label, or null when the plan has errors */
    fun applySwap(s: Studio, src: String, dst: String, plan: io.github.dezer04.sb3umodstudio.core.Weapons.SwapPlan): String? {
        val arc: Arc = plan.arc ?: return null
        val label = "Tukar senjata: ${src.substringAfterLast('/')} → ${dst.substringAfterLast('/')}"
        s.record(label) {
            s.edits[dst] = arc
            val n = LinkedHashMap<String, String>()
            for (m in arc.members) n[Studio.key(m.name, m.type)] = "tukar senjata: ${src.substringAfterLast('/')} → ${dst.substringAfterLast('/')}"
            s.notes[dst] = n
            s.pruneEdits(dst)
        }
        return label
    }
}
