// The Mod wizard without its UI (modwizard.js): the form's checks, the HD texture pack named the way Dolphin names
// the textures of the chosen base, the package built and applied again (Periksa), the .sb3umod, the Riivolution zip,
// the Dolphin texture zip, and opening a .sb3umod back into the studio.
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.Arc
import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.Dolphin
import io.github.dezer04.sb3umodstudio.core.Fflate
import io.github.dezer04.sb3umodstudio.core.Gltf
import io.github.dezer04.sb3umodstudio.core.HeadRow
import io.github.dezer04.sb3umodstudio.core.Sb3umod
import io.github.dezer04.sb3umodstudio.core.Tex
import io.github.dezer04.sb3umodstudio.core.TexIndexData

/** the Info step (the form fields, trimmed when read) */
data class ModForm(val id: String = "", val name: String = "", val version: String = "1.0", val author: String = "", val description: String = "", val license: String = "")

/** the wizard's choices besides the form */
data class ModOptions(
    val tested: List<String> = listOf("jp"), val basesOnly: Boolean = false, val testedExtra: List<String> = emptyList(),
    val texMode: String = "a", val hdBoth: Boolean = false, val hdMips: Boolean = true, val preview: ByteArray? = null,
)

class HdReport(val tags: List<String>, val differ: List<Triple<String, String, String>>, val shared: List<Triple<String, String, String>>,
               val conflicts: List<Triple<String, String, String>>, val ui: Int, val mipFiles: Int)
class HdPack(val files: LinkedHashMap<String, ByteArray>, val report: HdReport)

class Checked(val pkg: Sb3umod.Built, val check: Sb3umod.Applied, val notes: List<String>, val stamp: String, val hdWarn: List<String>?) {
    /** the Periksa report lines */
    @Suppress("UNCHECKED_CAST")
    fun report(previewIncluded: Boolean): List<String> {
        val m = pkg.manifest; val b = m["bases"] as Map<String, Any?>; val tested = (b["tested"] as List<Any?>).map { it.toString() }
        val files = m["files"] as List<Map<String, Any?>>
        return listOf("Lolos: paket diterapkan ulang ke game-mu tanpa masalah.",
            "${m["name"]} ${m["version"]} · ${m["id"]} · ${files.size} file · ${CharTex.fx(pkg.bytes.size / 1024.0, 0)} KB" + if (previewIncluded) " · preview.jpg" else "",
            "Base: ${if (b["any"] == true) "semua" else "hanya " + tested.joinToString(", ")} · diuji: ${tested.joinToString(", ").ifEmpty { "-" }}") +
            files.map { f -> "${(f["path"] as String).removePrefix("nativeWii/rom/")} · ${if (f["kind"] == "arc") "${(f["members"] as? List<*>)?.size ?: 0} member" else f["op"]}" } +
            pkg.copies.map { "+ salinan: $it" } + notes
    }
}

class OpenedPackage(val manifest: Map<String, Any?>, val files: Int, val preview: ByteArray?, val form: ModForm, val tested: List<String>?, val basesOnly: Boolean?) {
    val name: String get() = "${manifest["name"]} ${manifest["version"]}"
}

object ModPackage {
    const val PREVIEW_W = 640; const val PREVIEW_H = 360; const val PREVIEW_MAX = 512 * 1024
    const val APP_MIN = "1.0.8.1"

    /** the base tags offered under "Sudah diuji di": jp, the chosen .patch, earlier ones from opened packages */
    fun baseTags(base: BasePatch?, testedExtra: List<String>): List<Pair<String, String>> {
        val tags = ArrayList<Pair<String, String>>(); tags.add("jp" to "JP asli")
        if (base != null) tags.add(base.tag to base.label)
        for (t in testedExtra) if (tags.none { it.first == t }) tags.add(t to t)
        return tags
    }

    /** readMeta(): the manifest's meta, or the studio's message */
    fun readMeta(f0: ModForm, o: ModOptions): LinkedHashMap<String, Any?> {
        val f = ModForm(f0.id.trim(), f0.name.trim(), f0.version.trim(), f0.author.trim(), f0.description.trim(), f0.license.trim())
        if (!Sb3umod.ID_RE.matches(f.id)) throw IllegalArgumentException("ID hanya huruf kecil, angka, - dan _ (maks. 40), misal \"masamune-merah\".")
        if (f.name.isEmpty() || f.version.isEmpty() || f.author.isEmpty()) throw IllegalArgumentException("Isi nama, versi dan pembuat mod.")
        if (o.basesOnly && o.tested.isEmpty()) throw IllegalArgumentException("Centang minimal satu base yang sudah diuji, atau matikan \"Hanya boleh dimainkan di base yang dicentang\".")
        val bases = LinkedHashMap<String, Any?>(); bases["any"] = !o.basesOnly; bases["tested"] = ArrayList(o.tested)
        val meta = LinkedHashMap<String, Any?>()
        meta["id"] = f.id; meta["name"] = f.name; meta["version"] = f.version; meta["author"] = f.author; meta["description"] = f.description
        meta["app_min"] = APP_MIN; meta["bases"] = bases
        if (f.license.isNotEmpty()) meta["license"] = f.license
        return meta
    }

    /** the stamp of a check: the package is built again when any of this changed */
    fun stamp(s: Studio, form: ModForm, o: ModOptions): String =
        listOf(s.history.version, o.texMode, o.hdBoth, o.hdMips, form, o.tested, o.basesOnly, o.preview?.size, s.base?.fileName).toString()

    /**
     * hdTextures: the HD pack of every edited texture, named like Dolphin names the texture of the base it is played on.
     * both: names for JP and for the chosen translation base; mips: _mipN levels when the game's texture has mips.
     */
    fun hdTextures(s: Studio, both: Boolean, mips: Boolean, progress: (String) -> Unit = {}): HdPack {
        val files = LinkedHashMap<String, ByteArray>(); val byPath = LinkedHashMap<String, MutableList<HdPic>>()
        val differ = ArrayList<Triple<String, String, String>>(); val shared = ArrayList<Triple<String, String, String>>(); val conflicts = ArrayList<Triple<String, String, String>>()
        var ui = 0; var mipFiles = 0
        for (h in s.hd.values) byPath.getOrPut(h.path) { ArrayList() }.add(h)
        val base = s.base
        var baseFiles: Map<String, ByteArray> = emptyMap()
        if (base != null) {
            progress("Membaca patch terjemahan (nama tekstur HD mengikuti teksturnya)…")
            baseFiles = s.baseFiles(byPath.keys) { i, n -> progress("Membaca patch terjemahan… $i/$n") }
        }
        val tags = if (base == null) listOf("jp") else if (both) listOf("jp", base.tag) else listOf(base.tag)
        class Owner(val h: HdPic, val sig: String)
        class Name(val name: String, val mips: Int)
        val owner = HashMap<String, Owner>()
        fun nameOf(a: Arc, member: String, path: String): Name? {
            val m = a.get(member, ArcTypes.TEX) ?: return null; val p = a.get(member, ArcTypes.PLT)
            return Name(Dolphin.name(m.data, p?.data, Dolphin.mipSampling(a, member, path)), Tex.parse(m.data).mips)
        }
        for ((path, list) in byPath) {
            val jp = s.origArc(path); val patched = baseFiles[path]?.let { Arc.parse(it) }
            for (h in list) {
                if (Regex("^id\\\\texture\\\\", RegexOption.IGNORE_CASE).containsMatchIn(h.member) || path.contains("/rom/jpn/")) ui++
                val nj = nameOf(jp, h.member, path); val nb = if (patched != null) nameOf(patched, h.member, path) else nj
                if (nj == null && nb == null) continue
                if (base != null && nj != null && nb != null && nj.name != nb.name) differ.add(Triple(h.member, nj.name, nb.name))
                val targets = if (base == null) listOf(nj) else if (both) listOf(nj, nb) else listOf(nb ?: nj)
                val r = h.rgba
                val sig = "${h.w}x${h.h}:${r.size}:${r[0].toInt() and 255}${r[r.size shr 1].toInt() and 255}${r[r.size - 1].toInt() and 255}"
                for (t in targets) {
                    if (t == null) continue
                    val prev = owner[t.name]
                    if (prev != null && prev.h !== h) {
                        // the same game texture (same data and palette) edited twice: one file for both
                        val same = prev.sig == sig && prev.h.rgba.contentEquals(h.rgba)
                        val row = Triple(t.name, "${prev.h.path.substringAfterLast('/')} ${prev.h.member.substringAfterLast('\\')}", "${path.substringAfterLast('/')} ${h.member.substringAfterLast('\\')}")
                        (if (same) shared else conflicts).add(row)
                        if (same) continue
                    }
                    owner[t.name] = Owner(h, sig)
                    files[t.name + ".png"] = Gltf.encodePng(h.rgba, h.w, h.h)
                    if (mips && t.mips > 1) {
                        Dolphin.mipChain(h.rgba, h.w, h.h, t.mips).forEachIndexed { k, L -> files["${t.name}_mip${k + 1}.png"] = Gltf.encodePng(L.rgba, L.w, L.h); mipFiles++ }
                    }
                }
            }
        }
        return HdPack(files, HdReport(tags, differ, shared, conflicts, ui, mipFiles))
    }

    /** hdWarnings: one line per problem */
    fun hdWarnings(r: HdReport, s: Studio, both: Boolean): List<String> {
        val out = ArrayList<String>(); val base = s.base
        if (r.differ.isNotEmpty() && !both) out.add("${r.differ.size} tekstur berbeda antara JP dan ${if (base != null) base.id + " " + base.version else "patch"} (patch mengubahnya): namanya dihitung untuk base terjemahan saja, jadi paket ini hanya cocok di base itu. Pilih \"JP dan base terjemahan\" supaya cocok di keduanya.")
        if (base == null && r.ui > 0) out.add("${r.ui} tekstur menu/HUD: namanya dihitung untuk disc Jepang. Patch terjemahan mengubah sebagian besar tekstur menu, jadi di base terjemahan nama ini tidak cocok. Pilih .patch-nya (base, kanan atas) untuk memeriksa dan mengekspor untuk keduanya.")
        for (c in r.conflicts) out.add("${c.second} dan ${c.third} adalah tekstur game yang sama (${c.first}) dengan gambar berbeda: hanya yang terakhir dipakai.")
        for (c in r.shared) out.add("${c.second} dan ${c.third} adalah tekstur game yang sama: satu file untuk keduanya.")
        return out.distinct()
    }

    /** copyHeads: the ARCs that may hold copies of edited members (enemy / demo / player, plus the index's ARCs of edited textures) */
    fun copyHeads(s: Studio, edits: Map<String, Arc>, index: TexIndexData?, progress: (String) -> Unit): LinkedHashMap<String, List<HeadRow>> {
        val paths = ArrayList(Sb3umod.copyCandidates(s.game))
        if (index != null) {
            val want = HashSet<String>()
            for (a in edits.values) for (m in a.members) if (m.type == ArcTypes.TEX) want.add(m.name)
            for (i in 0 until index.count) if (index.names[index.rows[i * 4 + 1]] in want) paths.add(index.arcs[index.rows[i * 4]])
        }
        s.heads(paths) { i, n -> progress("Mencari salinan member di ARC lain… $i/$n") }
        val out = LinkedHashMap<String, List<HeadRow>>()
        for (p in paths) s.heads[p]?.let { out[p] = it }
        return out
    }

    /** makePackage: built and applied again to the player's game; throws with the studio's messages */
    fun make(s: Studio, form: ModForm, o: ModOptions, index: TexIndexData?, progress: (String) -> Unit = {}): Checked {
        val st = stamp(s, form, o)
        if (s.edits.isEmpty() && !(o.texMode == "b" && s.hd.isNotEmpty())) throw IllegalArgumentException("Belum ada perubahan untuk diekspor.")
        if (s.game.original == false) throw IllegalArgumentException("Game yang dibuka \"${s.game.known ?: "bukan dump asli"}\". Paket .sb3umod berisi selisih dari disc ASLI: buka dump asli Jepang (RVZ/ISO yang belum dipatch).")
        val meta = readMeta(form, o)
        var edits: Map<String, Arc> = s.edits
        val extra = LinkedHashMap<String, ByteArray>(); val notes = ArrayList<String>()
        var hdWarn: List<String>? = null
        if (o.texMode == "b") {
            // texture edits travel as the Dolphin pack: their members go back to the original in the ARC ops
            val e2 = LinkedHashMap<String, Arc>()
            for ((p, arc) in s.edits) {
                val orig = s.origArc(p)
                val copy = Arc(arc.version, arc.members.mapTo(ArrayList()) { m -> if (s.hd.containsKey(p + "|" + m.name) && m.type == ArcTypes.TEX) orig.get(m.name, m.type) ?: m else m })
                if (copy.members.any { m -> val om = orig.get(m.name, m.type); om == null || !om.data.contentEquals(m.data) } || copy.members.size != orig.members.size) e2[p] = copy
            }
            edits = e2
            val hd = hdTextures(s, o.hdBoth, o.hdMips, progress)
            for ((n, b) in hd.files) extra["textures/$n"] = b
            notes.add("Paket tekstur HD: ${hd.files.size} PNG (${hd.report.mipFiles} level mip), nama untuk base ${hd.report.tags.joinToString(" + ")}")
            val warns = hdWarnings(hd.report, s, o.hdBoth)
            notes.addAll(warns)
            meta["textures_base"] = hd.report.tags
            val limited = (hd.report.differ.isNotEmpty() && !o.hdBoth) || (s.base == null && hd.report.ui > 0)
            if (limited) {
                @Suppress("UNCHECKED_CAST") val bases = meta["bases"] as LinkedHashMap<String, Any?>
                @Suppress("UNCHECKED_CAST") val tested = bases["tested"] as List<String>
                bases["any"] = false
                bases["tested"] = LinkedHashSet(hd.report.tags + tested.filter { it in hd.report.tags }).toList()
                notes.add("bases.any = false: hanya untuk ${(bases["tested"] as List<*>).joinToString(", ")}.")
            }
            hdWarn = warns
        } else {
            val hdOnly = s.hd.values.count { !it.inMember }       // larger pictures kept only for the HD pack
            if (hdOnly > 0) notes.add("$hdOnly tekstur ukuran HD tidak ikut (pilih \"Paket tekstur HD\" di langkah Perubahan).")
        }
        o.preview?.let { extra["preview.jpg"] = it }
        val heads = copyHeads(s, edits, index, progress)
        val pkg = Sb3umod.buildPackage(meta, edits, s.game, log = progress, heads = heads, extra = extra)
        progress("Memeriksa paket (diterapkan ulang ke game)…")
        val check = Sb3umod.applyPackages(s.game, listOf(Sb3umod.readPackage(pkg.bytes)))
        if (check.refused.isNotEmpty()) throw IllegalArgumentException("Paket gagal diperiksa: " + check.refused[0].second)
        return Checked(pkg, check, notes, st, hdWarn)
    }

    /** the .sb3umod's file name */
    fun fileName(c: Checked) = "${c.pkg.manifest["id"]}-${c.pkg.manifest["version"]}.sb3umod"

    /** Zip Riivolution: the package merged onto the base (the translation's files when a .patch is chosen); (zip, log lines) */
    fun riivolution(s: Studio, c: Checked, progress: (String) -> Unit = {}): Pair<ByteArray, List<String>> {
        val log = ArrayList<String>()
        var base: (String) -> ByteArray? = { null }
        if (s.base != null) {
            @Suppress("UNCHECKED_CAST") val needed = (c.pkg.manifest["files"] as List<Map<String, Any?>>).map { it["path"] as String }
            progress("Membaca patch terjemahan…")
            val files = s.baseFiles(needed) { i, n -> progress("Membaca patch terjemahan… $i/$n") }
            log.add("Patch terjemahan: ${files.size} dari ${needed.size} file ikut dari patch.")
            base = { files[it] }
        }
        progress("Menggabungkan…")
        val res = Sb3umod.applyPackages(s.game, listOf(Sb3umod.readPackage(c.pkg.bytes)), base)
        if (res.refused.isNotEmpty()) throw IllegalArgumentException(res.refused[0].second)
        log.add("Zip Riivolution: ${res.files.size} file. Ekstrak ke folder Load/Riivolution Dolphin (gabung dengan yang sudah ada), " +
            "lalu klik kanan game → Start with Riivolution Patches → aktifkan \"Mods\". Mulai game dari awal (jangan load state).")
        return Sb3umod.riivolutionZip(res.files, res.create) to log
    }
    fun riivolutionName(c: Checked) = "sb3umods-${c.pkg.manifest["id"]}-riivolution.zip"

    /** Zip tekstur Dolphin: S3HJ08/<name>.png (stored); (zip, log lines) */
    fun dolphinZip(s: Studio, both: Boolean, mips: Boolean, progress: (String) -> Unit = {}): Pair<ByteArray, List<String>> {
        if (s.hd.isEmpty()) throw IllegalArgumentException("Belum ada tekstur yang diubah.")
        val pack = hdTextures(s, both, mips, progress)
        val log = ArrayList<String>()
        for (w in hdWarnings(pack.report, s, both)) log.add("Peringatan: $w")
        val z = pack.files.map { (n, b) -> Fflate.ZipEntry("S3HJ08/$n", b, 0, Sb3umod.MTIME) }
        log.add("Zip tekstur Dolphin: ${pack.files.size} PNG. Ekstrak ke folder Load/Textures Dolphin (jadi Load/Textures/S3HJ08/...), " +
            "aktifkan Graphics → Advanced → Load Custom Textures." + if (s.base != null) "" else " Nama mengikuti disc Jepang asli: tekstur yang diterjemahkan patch tidak cocok bila kamu main dengan patch (pilih base di kanan atas).")
        return Fflate.zip(z) to log
    }
    const val DOLPHIN_ZIP = "S3HJ08-tekstur.zip"

    /** Buka .sb3umod: applied to the game as one undo step; the form's values from its manifest */
    @Suppress("UNCHECKED_CAST")
    fun open(s: Studio, bytes: ByteArray): OpenedPackage {
        val p = Sb3umod.readPackage(bytes)
        val res = Sb3umod.applyPackages(s.game, listOf(p))
        if (res.refused.isNotEmpty()) throw IllegalArgumentException(res.refused[0].second)
        val id = p.manifest["id"]; val ver = p.manifest["version"]
        s.record("Buka paket $id $ver") {
            for ((path, b) in res.files) {
                s.edits[path] = Arc.parse(b)
                val n = LinkedHashMap<String, String>()
                val fe = (p.manifest["files"] as List<Map<String, Any?>>).firstOrNull { it["path"] == path }
                for (m in (fe?.get("members") as? List<Map<String, Any?>>) ?: emptyList())
                    n[(m["member"] as String) + ":" + java.lang.Long.parseLong(m["type"] as String, 16)] = "dari paket $id $ver"
                s.notes[path] = n
                s.pruneEdits(path)
            }
        }
        fun str(k: String) = p.manifest[k]?.toString() ?: ""
        val bases = p.manifest["bases"] as? Map<String, Any?>
        val tested = (bases?.get("tested") as? List<Any?>)?.map { it.toString() }
        return OpenedPackage(p.manifest, res.files.size, p.files["preview.jpg"], ModForm(str("id"), str("name"), str("version"), str("author"), str("description"), str("license")),
            tested, bases?.let { it["any"] == false })
    }
}
