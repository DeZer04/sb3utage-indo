// .sb3umod v1 (docs/sb3umod-spec.md; port of sb3umod.js): build a package from edited ARCs against the player's
// original JP files (member ops, VCDIFF payloads, SHA-1s, copies of shared members), read and apply packages with the
// spec's merge, and zip a Riivolution folder for Dolphin. Same rules as tools/sb3umod/modpkg.py.
package io.github.dezer04.sb3umodstudio.core

object Sb3umod {
    val ID_RE = Regex("^[a-z0-9_-]{1,40}$")
    /** Date.UTC(2026, 0, 1): the zip entries' time */
    const val MTIME = 1767225600000L

    /** where byte-identical copies of player members live: ARCs under rom/enemy, rom/demo, rom/player */
    fun copyCandidates(game: Game): List<String> = game.sizes.keys.filter {
        it.endsWith(".arc") && (it.startsWith("nativeWii/rom/enemy/") || it.startsWith("nativeWii/rom/demo/") || it.startsWith("nativeWii/rom/player/"))
    }.sorted()

    class Built(val bytes: ByteArray, val manifest: LinkedHashMap<String, Any?>, val copies: List<String>)

    private class MemberOp(val path: String, val o: LinkedHashMap<String, Any?>, val flags: Int)

    /**
     * Where a sound file holds the same bytes as the game's own: at(i) = the place in `orig` of the 16 bytes `data` has at
     * i, or -1; share = how much of `data` is found (silence left out): 0 for a new recording.
     */
    class SameSound(private val orig: ByteArray, private val data: ByteArray) {
        private var bits = 12
        private val table: IntArray
        val share: Double
        init {
            while (1 shl bits < orig.size shr 2) bits++
            table = IntArray(1 shl bits) { -1 }
            var i = 0
            while (i + 16 <= orig.size) { val h = hash(orig, i); if (h >= 0) table[h] = i; i += 8 }
            var n = 0; var same = 0
            i = 0
            while (i + 16 <= data.size) { if (hash(data, i) >= 0) { n++; if (at(i) >= 0) same++ }; i += 8 }
            share = if (n > 0) same.toDouble() / n else 0.0
        }
        private fun hash(b: ByteArray, i: Int): Int {
            var h = 0; var any = 0; var k = 0
            while (k < 16) { val v = b.u8(i + k) or (b.u8(i + k + 1) shl 8) or (b.u8(i + k + 2) shl 16) or (b.u8(i + k + 3) shl 24); any = any or v; h = (h xor v) * 0x9e3779b1.toInt(); h = h xor (h ushr 15); k += 4 }
            return if (any != 0) h ushr (32 - bits) else -1
        }
        private fun holds(p: Int, i: Int): Boolean { for (k in 0 until 16) if (orig[p + k] != data[i + k]) return false; return true }
        fun at(i: Int): Int {
            if (i % 8 != 0 || i + 16 > data.size) return -1
            if (i + 16 <= orig.size && holds(i, i)) return i
            val h = hash(data, i); val p = if (h < 0) -1 else table[h]
            return if (p >= 0 && holds(p, i)) p else -1
        }
    }

    /**
     * edits: disc path -> Arc as the modder wants it; whole: disc path -> bytes of files that are replaced as they are
     * (sounds); meta: id, name, version, author, description, ... (in order). heads: the ARC tables to look for copies in
     * (only asked for when there is something to find). The game must be the original JP disc (the payloads are diffs against it).
     */
    fun buildPackage(meta: Map<String, Any?>, edits: Map<String, Arc>, game: Game, copies: Boolean = true, log: (String) -> Unit = {},
                     heads: (() -> Map<String, List<HeadRow>>)? = null, extra: Map<String, ByteArray> = emptyMap(),
                     zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), whole: Map<String, () -> ByteArray> = emptyMap()): Built {
        val files = LinkedHashMap<String, LinkedHashMap<String, Any?>>()
        val payloads = LinkedHashMap<String, ByteArray>(); val byContent = HashMap<String, String>()
        var n = 0
        fun putPayload(src: ByteArray?, dst: ByteArray, op: String, near: ((Int) -> Int)? = null): String {
            val k = (if (src != null) sha1Hex(src) else "") + ":" + sha1Hex(dst) + ":" + op
            byContent[k]?.let { return it }
            n++
            val name: String; val data: ByteArray
            if (op == "patch") {
                data = if (near != null) Vcdiff.encode(src!!, dst, 4, near) else Vcdiff.encode(src!!, dst)
                if (!Vcdiff.decode(src, data, dst.size).contentEquals(dst)) throw IllegalStateException("VCDIFF round trip failed")
                name = "payload/${n.toString().padStart(4, '0')}.vcdiff"
            } else { data = dst; name = "payload/${n.toString().padStart(4, '0')}.bin" }
            payloads[name] = data; byContent[k] = name
            return name
        }
        val memberOps = ArrayList<MemberOp>()                             // members that may have copies in other ARCs
        for (path in edits.keys.sorted()) {
            val mod = edits.getValue(path)
            log("Membandingkan " + path.substringAfterLast('/') + "…")
            val od = game.read(path) ?: throw IllegalArgumentException("File asli tidak ada di game: $path")
            val oa = Arc.parse(od)
            val ops = ArrayList<LinkedHashMap<String, Any?>>()
            var prev: Member? = null
            for (m in mod.members) {
                val om = oa.get(m.name, m.type); val th = hex8(m.type)
                if (om != null && om.data.contentEquals(m.data)) { prev = m; continue }
                if (om != null) {
                    val o = jo("member" to m.name, "type" to th, "flags" to m.flags, "op" to "patch", "src_size" to om.size, "src_sha1" to sha1Hex(om.data),
                        "dst_size" to m.size, "dst_sha1" to sha1Hex(m.data), "payload" to putPayload(om.data, m.data, "patch"))
                    ops.add(o); if (!SoundList.isTableRow(path, m.type)) memberOps.add(MemberOp(path, o, om.flags))
                } else {
                    val o = jo("member" to m.name, "type" to th, "flags" to m.flags, "op" to "add", "dst_size" to m.size, "dst_sha1" to sha1Hex(m.data),
                        "payload" to putPayload(null, m.data, "add"))
                    if (prev != null) o["after"] = prev.name + ":" + hex8(prev.type)
                    ops.add(o)
                }
                prev = m
            }
            val keys = mod.members.map { it.key }.toHashSet()
            for (om in oa.members) {
                if (om.key in keys) continue
                val o = jo("member" to om.name, "type" to hex8(om.type), "op" to "remove", "src_size" to om.size, "src_sha1" to sha1Hex(om.data))
                ops.add(o); memberOps.add(MemberOp(path, o, om.flags))
            }
            if (ops.isNotEmpty()) files[path] = jo("path" to path, "kind" to "arc", "orig_size" to od.size, "members" to ops)
        }
        for (path in whole.keys.sorted()) {
            log("Menambahkan " + path.substringAfterLast('/') + "…")
            val od = game.read(path); val data = whole.getValue(path)()
            if (od != null && od.contentEquals(data)) continue
            val dst = jo("dst_size" to data.size, "dst_sha1" to sha1Hex(data))
            if (od == null) { files[path] = jo("path" to path, "kind" to "file", "op" to "add").also { it.putAll(dst); it["payload"] = putPayload(null, data, "add") }; continue }
            // the game's own sound with something changed travels as a diff; anything new as a whole file
            val twin = SameSound(od, data); val op = if (twin.share > 0.05) "patch" else "replace"
            files[path] = jo("path" to path, "kind" to "file", "op" to op, "orig_size" to od.size, "src_size" to od.size, "src_sha1" to sha1Hex(od)).also {
                it.putAll(dst); it["payload"] = putPayload(if (op == "patch") od else null, data, op, twin::at) }
        }
        val found = ArrayList<String>()
        val lists = ArrayList<Triple<String, String, String>>()
        if (copies && memberOps.isNotEmpty()) {
            log("Mencari salinan member di ARC lain…")
            val tables = heads?.invoke() ?: game.heads(copyCandidates(game)) { i, k -> log("Mencari salinan member… $i/$k") }
            for (mo in memberOps) {
                val o = mo.o
                val type = java.lang.Long.parseLong(o["type"] as String, 16).toInt()
                for ((other, rows) in tables) {
                    if (other == mo.path || edits.containsKey(other)) continue
                    if (rows.none { it.first == o["member"] && it.second == type && it.third == o["src_size"] }) continue
                    val om = Arc.parse(game.read(other)!!).get(o["member"] as String, type)
                    if (om == null || sha1Hex(om.data) != o["src_sha1"]) continue
                    var f = files[other]
                    if (f == null) {
                        val sz = game.sizes[other] ?: -1
                        f = jo("path" to other, "kind" to "arc", "orig_size" to (if (sz > 0) sz.toInt() else game.read(other)!!.size), "members" to ArrayList<LinkedHashMap<String, Any?>>())
                        files[other] = f
                    }
                    @Suppress("UNCHECKED_CAST") val fm = f["members"] as MutableList<LinkedHashMap<String, Any?>>
                    if (fm.any { it["member"] == o["member"] && it["type"] == o["type"] }) continue
                    val c = LinkedHashMap(o)
                    if (c["op"] != "remove") c["flags"] = if (c["flags"] != mo.flags) c["flags"] else om.flags
                    fm.add(c)
                    found.add("$other ${o["member"]}")
                    if (type == ArcTypes.ECO && o["op"] == "patch") lists.add(Triple(mo.path, other, o["member"] as String))
                    // a model patched here may name textures the mod ADDS next to it: the copy's ARC gets those members too
                    if (o["type"] == "58a15856" && o["op"] == "patch") {
                        @Suppress("UNCHECKED_CAST") val srcOps = files[mo.path]!!["members"] as List<LinkedHashMap<String, Any?>>
                        for (x in srcOps.filter { it["op"] == "add" && it["type"] == "241f5deb" }) {
                            if (fm.none { it["member"] == x["member"] && it["type"] == x["type"] }) { fm.add(LinkedHashMap(x)); found.add("$other + ${x["member"]}") }
                        }
                    }
                }
            }
        }
        // a list of effects patched here may name effects the mod ADDS next to it: the copy's ARC (the character as an
        // opponent) gets those too, pictures before its first effect and effects before the list, as the game has them
        for ((path, other, list) in lists) {
            @Suppress("UNCHECKED_CAST") val fm = files.getValue(other)["members"] as MutableList<LinkedHashMap<String, Any?>>
            @Suppress("UNCHECKED_CAST") val src = files.getValue(path)["members"] as List<LinkedHashMap<String, Any?>>
            val names = Arc.parse(game.read(other)!!).members.mapTo(ArrayList()) { it.key to it.type }
            for (x in src.filter { it["op"] == "add" && Regex("^effect\\\\", RegexOption.IGNORE_CASE).containsMatchIn(it["member"] as String) }) {
                val type = java.lang.Long.parseLong(x["type"] as String, 16).toInt(); val key = "${x["member"]}:${x["type"]}"
                if (names.any { it.first == key } || fm.any { it["member"] == x["member"] && it["type"] == x["type"] }) continue
                val at = names.indexOfFirst { m -> if (type == ArcTypes.EFL || type == ArcTypes.E2D) m.first == list + ":" + hex8(ArcTypes.ECO)
                    else m.second in setOf(ArcTypes.EFL, ArcTypes.E2D, ArcTypes.ECO, ArcTypes.MEF) }
                val c = LinkedHashMap(x)
                if (at > 0) c["after"] = names[at - 1].first else c.remove("after")
                names.add(if (at < 0) names.size else at, key to type)
                fm.add(c); found.add("$other + ${x["member"]}")
            }
        }
        val manifest = LinkedHashMap<String, Any?>()
        manifest["format"] = "sb3umod"; manifest["format_version"] = 1; manifest["game"] = "S3HJ08"
        manifest.putAll(meta)
        manifest["requires"] = meta["requires"] ?: emptyList<String>()
        manifest["conflicts"] = meta["conflicts"] ?: emptyList<String>()
        manifest["files"] = files.keys.sorted().map { files.getValue(it) }
        val errs = checkManifest(manifest, payloads.keys + extra.keys)
        if (errs.isNotEmpty()) throw IllegalArgumentException("mod.json: " + errs.joinToString("; "))
        val z = ArrayList<Fflate.ZipEntry>()
        z.add(Fflate.ZipEntry("mod.json", Json.stringify(manifest, 1).toByteArray(Charsets.UTF_8), 6, MTIME))
        // sound hardly gets smaller, and a silent song would look like a zip bomb to the library: big ones are stored
        for (k in payloads.keys.sortedWith(jsArraySort)) z.add(Fflate.ZipEntry(k, payloads.getValue(k), if (k.endsWith(".bin") && payloads.getValue(k).size > 1 shl 20) 0 else 6, MTIME))
        for (k in extra.keys.sortedWith(jsArraySort)) z.add(Fflate.ZipEntry(k, extra.getValue(k), 0, MTIME))      // PNGs are compressed
        return Built(Fflate.zip(z, zone), manifest, found)
    }

    /** Array.prototype.sort() of [key, value] pairs: by "key,..." strings */
    private val jsArraySort = Comparator<String> { a, b -> "$a,".compareTo("$b,") }

    @Suppress("UNCHECKED_CAST")
    fun checkManifest(man: Map<String, Any?>, names: Set<String>?): List<String> {
        val err = ArrayList<String>()
        if (man["format"] != "sb3umod") err.add("format")
        val fv = (man["format_version"] as? Number)?.toDouble()
        if (fv == null || !(fv >= 1)) err.add("format_version")
        else if (fv > 1) err.add("format_version ${jsNum(fv)} lebih baru dari studio ini")
        if (man["game"] != "S3HJ08") err.add("game")
        if (!ID_RE.matches((man["id"] as? String) ?: "")) err.add("id harus [a-z0-9_-]{1,40}")
        for (k in listOf("name", "version", "author")) if (!truthy(man[k])) err.add("$k kosong")
        val files = man["files"] as? List<Any?>
        if (files == null || (files.isEmpty() && !(names != null && names.any { it.startsWith("textures/") }))) err.add("files kosong")
        for (f0 in files ?: emptyList()) {
            val f = f0 as? Map<String, Any?> ?: continue
            val path = f["path"] as? String ?: ""
            if (!path.startsWith("nativeWii/") || path.split('/').any { it.isEmpty() || it == "." || it == ".." }) err.add("path ${f["path"] ?: "undefined"}")
            val ops = if (f["kind"] == "arc") (f["members"] as? List<Map<String, Any?>> ?: emptyList()) else listOf(f)
            for (o in ops) {
                if (o["op"] !in listOf("patch", "replace", "add", "remove")) err.add("op ${o["op"] ?: "undefined"}")
                if (o["op"] != "remove" && o["op"] != null && names != null && o["payload"] !in names) err.add("payload ${o["payload"] ?: "undefined"}")
            }
        }
        return err
    }
    private fun truthy(v: Any?) = when (v) { null -> false; is String -> v.isNotEmpty(); is Boolean -> v; is Number -> v.toDouble() != 0.0 && !v.toDouble().isNaN(); else -> true }

    class Package(val manifest: Map<String, Any?>, val files: Map<String, ByteArray>, val sha256: String) {
        val id: String get() = manifest["id"] as String
        val name: String get() = manifest["name"] as? String ?: id
    }

    fun readPackage(bytes: ByteArray): Package {
        val files = try { Fflate.unzip(bytes) } catch (e: Exception) { throw IllegalArgumentException("Bukan paket .sb3umod (zip rusak).") }
        val mj = files["mod.json"] ?: throw IllegalArgumentException("Bukan paket .sb3umod (mod.json tidak ada).")
        @Suppress("UNCHECKED_CAST") val manifest = Json.parse(String(mj, Charsets.UTF_8)) as Map<String, Any?>
        val errs = checkManifest(manifest, files.keys)
        if (errs.isNotEmpty()) throw IllegalArgumentException("mod.json: " + errs.joinToString("; "))
        return Package(manifest, files, sha256Hex(bytes))
    }

    @Suppress("UNCHECKED_CAST")
    private fun strList(v: Any?): List<String> = (v as? List<Any?>)?.map { it.toString() } ?: emptyList()

    /**
     * The rules weighed before merging: {id: reason} of the mods that stay off. Base tag "jp" or "id@version"; conflicts
     * from the top of the order down; requires: kept and lower in the order. `packages` lowest priority first.
     */
    fun precheck(packages: List<Package>, baseTag: String = "jp", already: Map<String, String> = emptyMap()): LinkedHashMap<String, String> {
        val refused = LinkedHashMap(already); val baseId = baseTag.split('@')[0]
        for (p in packages) {
            val m = p.manifest; val id = m["id"] as String
            if (refused.containsKey(id)) continue
            @Suppress("UNCHECKED_CAST") val b = m["bases"] as? Map<String, Any?> ?: emptyMap()
            val tested = strList(b["tested"])
            if (b["any"] == false && baseTag !in tested && baseId !in tested) refused[id] = "hanya untuk: " + tested.joinToString(", ")
        }
        val kept = ArrayList<Package>()
        for (i in packages.indices.reversed()) {
            val m = packages[i].manifest
            if (refused.containsKey(m["id"])) continue
            val clash = kept.firstOrNull { k -> strList(m["conflicts"]).contains(k.manifest["id"]) || strList(k.manifest["conflicts"]).contains(m["id"]) }
            if (clash != null) refused[m["id"] as String] = "tidak bisa aktif bersama " + clash.manifest["name"] else kept.add(0, packages[i])
        }
        var again = true
        while (again) {
            again = false
            var i = 0
            while (i < kept.size && !again) {
                for (need in strList(kept[i].manifest["requires"])) {
                    val at = kept.indexOfFirst { it.manifest["id"] == need }
                    if (at in 0 until i) continue
                    refused[kept[i].manifest["id"] as String] = if (at < 0) "butuh mod $need aktif" else "butuh $need di bawahnya dalam urutan"
                    kept.removeAt(i); again = true; break
                }
                i++
            }
        }
        return refused
    }

    private class Op(val op: String, val name: String, val type: Int, val flags: Int, val after: String?, val data: ByteArray?)
    private class FileOps(val kind: String, val data: ByteArray? = null, val ops: List<Op> = emptyList())

    /** where a member the base lacks goes: after `after`, else after its neighbour in the original, else last/first */
    private fun insertAt(arc: Arc, orig: Arc?, o: Op): Int {
        if (o.after != null) { val k = arc.members.indexOfFirst { it.key == o.after }; if (k >= 0) return k + 1 }
        val i = if (o.op == "add" || orig == null) -1 else orig.find(o.name, o.type)
        for (j in i - 1 downTo 0) { val k = arc.find(orig!!.members[j].name, orig.members[j].type); if (k >= 0) return k + 1 }
        return if (o.op == "add" || i < 0) arc.members.size else 0
    }

    class Applied(val files: LinkedHashMap<String, ByteArray>, val create: Boolean, val refused: List<Pair<String, String>>, val kept: List<String>)

    /** the spec's merge of packages (lowest priority first) onto a base: `base(path)` = the translation patch's file or null */
    fun applyPackages(game: Game, packages: List<Package>, base: (String) -> ByteArray? = { null }, baseTag: String = "jp"): Applied {
        val failed = LinkedHashMap<String, String>()
        var refused: LinkedHashMap<String, String>
        var active: MutableList<Pair<Package, Map<String, FileOps>>>
        while (true) {
            refused = precheck(packages, baseTag, failed)
            active = ArrayList()
            var again = false
            for (pkg in packages) {
                if (refused.containsKey(pkg.id)) continue
                try { active.add(pkg to resolveOps(game, pkg)) } catch (e: IllegalArgumentException) { failed[pkg.id] = e.message ?: ""; again = true; break }
            }
            if (!again) break
        }
        val paths = active.flatMap { it.second.keys }.toSortedSet().toList()
        val files = LinkedHashMap<String, ByteArray>()
        var create = false
        for (path in paths) {
            val fromBase = base(path); val od = game.read(path)
            var current = fromBase ?: od
            var arc: Arc? = null; var orig: Arc? = null
            for ((_, opsByPath) in active) {
                val e = opsByPath[path] ?: continue
                if (e.kind == "file") { current = e.data; arc = null; if (od == null && fromBase == null) create = true; continue }
                if (arc == null) arc = Arc.parse(current!!)
                if (orig == null) orig = Arc.parse(od!!)
                for (o in e.ops) {
                    val i = arc.find(o.name, o.type)
                    if (o.op == "remove") { if (i >= 0) arc.members.removeAt(i) }
                    else if (i >= 0) arc.members[i].setData(o.data!!, o.flags)
                    else arc.members.add(insertAt(arc, orig, o), Member(o.name, o.type, o.flags, data = o.data))
                }
            }
            files[path] = arc?.build() ?: current!!
        }
        return Applied(files, create, refused.entries.map { it.key to it.value }, active.map { it.first.id })
    }

    @Suppress("UNCHECKED_CAST")
    private fun resolveOps(game: Game, pkg: Package): Map<String, FileOps> {
        val out = LinkedHashMap<String, FileOps>(); val arcs = HashMap<String, Arc>()
        fun num(v: Any?): Long? = (v as? Number)?.let { if (it.toDouble() == Math.floor(it.toDouble())) it.toLong() else null }
        fun result(o: Map<String, Any?>, src: ByteArray?, what: String): ByteArray? {
            if (o["op"] != "add") {
                if (src == null) throw IllegalArgumentException("$what: tidak ada di disc asli")
                if (src.size.toLong() != num(o["src_size"]) || sha1Hex(src) != o["src_sha1"]) throw IllegalArgumentException("$what: berbeda dari disc asli")
            }
            if (o["op"] == "remove") return null
            val pl = pkg.files[o["payload"]] ?: throw IllegalArgumentException("$what: payload ${o["payload"]} tidak ada")
            val dstSize = num(o["dst_size"])?.toInt() ?: -1
            val res = if (o["op"] == "patch") Vcdiff.decode(src!!, pl, dstSize) else pl
            if (res.size != dstSize || sha1Hex(res) != o["dst_sha1"]) throw IllegalArgumentException("$what: hasil tidak cocok")
            return res
        }
        for (f in pkg.manifest["files"] as List<Map<String, Any?>>) {
            val path = f["path"] as String
            val od = game.read(path); val name = path.substringAfterLast('/')
            val orig = num(f["orig_size"])
            if (orig != null && orig >= 0 && (od == null || od.size.toLong() != orig)) throw IllegalArgumentException("$name: bukan file disc asli (ukuran berbeda)")
            if (f["kind"] == "file") { out[path] = FileOps("file", result(f, if (f["op"] == "add") null else od, name)); continue }
            if (od == null) throw IllegalArgumentException("$name: tidak ada di disc asli")
            val oa = arcs.getOrPut(path) { Arc.parse(od) }
            val ops = (f["members"] as List<Map<String, Any?>>).map { m ->
                val type = java.lang.Long.parseLong(m["type"] as String, 16).toInt(); val om = oa.get(m["member"] as String, type)
                Op(m["op"] as String, m["member"] as String, type, num(m["flags"])?.toInt() ?: 0, m["after"] as? String,
                    result(m, om?.data, "$name ${m["member"]}"))
            }
            out[path] = FileOps("arc", ops = ops)
        }
        return out
    }

    /** the layer's XML, the same text as tools/sb3umod and the app write */
    fun riivolutionXml(create: Boolean = false) = """<wiidisc version="1" root="">
  <id game="S3H" disc="0" version="0" />
  <options>
    <section name="Sengoku Basara 3 Utage (Mods)">
      <option name="Mods" default="1">
        <choice name="Aktif">
          <patch id="sb3umods" />
        </choice>
      </option>
    </section>
  </options>
  <patch id="sb3umods">
    <folder external="/sb3umods" disc="/nativeWii" create="${if (create) "true" else "false"}" recursive="true" />
  </patch>
</wiidisc>
"""

    /** a zip for Dolphin's Load/Riivolution/: riivolution/zz_sb3umods.xml + sb3umods/<below nativeWii> */
    fun riivolutionZip(files: Map<String, ByteArray>, create: Boolean = false, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): ByteArray {
        val z = ArrayList<Fflate.ZipEntry>()
        z.add(Fflate.ZipEntry("riivolution/zz_sb3umods.xml", riivolutionXml(create).toByteArray(Charsets.UTF_8), 6, MTIME))
        for ((p, d) in files) z.add(Fflate.ZipEntry("sb3umods/" + p.substring("nativeWii/".length), d, if (SoundList.isSoundPath(p)) 0 else 1, MTIME))
        return Fflate.zip(z, zone)
    }
}
