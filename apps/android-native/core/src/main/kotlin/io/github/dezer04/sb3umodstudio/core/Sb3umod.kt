// .sb3umod (docs/sb3umod-spec.md; port of sb3umod.js): build a package from edited ARCs against the player's original JP
// files (member ops, VCDIFF payloads, SHA-1s, copies of shared members), read and apply packages with the spec's merge,
// and zip a Riivolution folder for Dolphin. Same rules as tools/sb3umod/modpkg.py. Extra playable characters
// (`characters`, files below nativeWii/roster/<mod>/<char>/, `from`, `copy`) as on the web; skins (another mod's
// character changed) are read and merged, not made here.
package io.github.dezer04.sb3umodstudio.core

object Sb3umod {
    val ID_RE = Regex("^[a-z0-9_-]{1,40}$")
    /** 2: `from` on files and `characters`; 3: `former_ids`; 4: `patch` in a skin; 5: `copy` in an add */
    const val FORMAT_VERSION = 5
    val CHAR_ID_RE = Regex("^[a-z0-9_]{1,24}$")
    /** the game's generals, pl000..pl029 */
    const val BASE_COUNT = 30
    const val ROSTER_DIR = "nativeWii/roster/"
    const val ROSTER_PATH = "nativeWii/roster/roster.toml"
    const val SELECT_ARC_PATH = "nativeWii/roster/select.arc"
    const val ELEMENT7_ARC_PATH = "nativeWii/roster/element7.arc"
    /** a character's own element on the select screen (the runtime's element ids 1..7 in this order; quake = B4S's 7th) */
    val ROSTER_ELEMENTS = listOf("fire", "lightning", "dark", "light", "ice", "wind", "quake")
    const val ROSTER_BASE_TITLE = "Basara 3 Utage"
    /** the select screen's page groups after the game's own page, in page order: id, title; without a `group` a character is in 'mod' */
    val ROSTER_GROUPS = listOf("b4s" to "Basara 4 Sumeragi", "b2h" to "Basara 2 Heroes", "yd" to "Sanada Yukimura-den", "npc" to "Utage NPC Generals", "mod" to "Mods")
    /** the page title canvas the runtime draws into, and the icon of element 7: the same bytes in every applier (modpkg.py) */
    private const val SELECT_ARC_B64 = "AENSQQAHAAFyb3N0ZXJcc2VsZWN0XHRpdGxlAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJB9d" +
        "6wAAAOMACAoCAAAAWHja7c09SgQxGAbgb1bsRDzClmtn4QFstrWQAadSUFIIKwszWbC08woewjMas1FEZKxsnyfk78ubJIZ1HxEv" +
        "tS9jxt2YpvdSF123jJNYjNttrruh9tW+WtrZjwuPbexqe/vKzOduvnOvdb6IP/Tr4axm9ucHpZTnlu3a/7H4vHf462UAAAAAAAAA" +
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACYc9ynp7wb07S6vD6/Om21oylt" +
        "0n2+zQ95k/7z+Af+PB4b"
    private const val ELEMENT7_ARC_B64 = "AENSQQAHAAFyb3N0ZXJcZWxlbWVudDdcaWNvbgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJB9d6wAA" +
        "BKAABAoCAAAAWHja7dnBa9tWAAZweaI4l23Jf5AsYUluHhvsmikuTcwYoWQstwXJGp69NpBm0GOaWJu8auCDDj740KRWiMEq8cEHHXSw" +
        "izV0UIYHOTSHwOxNAQeU4kIHOSx7T7KytY3pxugY9PsJ50nW05Pa8L2n98IsXV1kGOZb8hllLsGvird+P6d7d0aZYeaN1ZWVNXKwRD5T" +
        "5BM5p+cif7nghv+TfLNe6de5vN4XF/UKpJxhBli8uhQjdeh59vz8fD2ou77kn1xn6PGV51r+DwzTW47EGJkLjmP+dwuMqs0wSlJP1z1t" +
        "2vQMvWiF/6mqtuBfZXrlhCLMMEXXcMz9raFBd5C5GLkDAwCvTOy5VNOMBgmWOZrgWmWUWY4Ujw1H1WoVkt35ulfNFDSFL1p5gWyb5r42" +
        "RPfULD26ZCPfalOm5+/zpNamuun/zPrXZw29YC2TrldPkJYVlbRc0Kp3615wvuiGzxb0Hgyjp2nvMcwY5Gm06bD/edm/DOD1NcMUrKDU" +
        "M/0y0S/TZBR2tqJ5wagEWSX58lNazSh8mN+XbWH2Sa+wTY54M+6lFKH08Gm5l1O43U6VzfOO1pMPLHPizO6mbNGRejl30hZt0b+a3KW4" +
        "EbRhi5WGSkpHaibVDXpmK2o6hhM8CX1KNavwejq4H+mLrODVSc/0y0S/TM/gFw/Qz/mgMsz5oPIi4cFev1Q4P7P3dxsK1xSflr2Uyh9F" +
        "ad53H9KjA6spduccySbnjqIk55J7jR79uTlSuBnjeZ7mfa9D3iI2W1KpQVs3JyqderzAhzl/oRRoP1DNhDkfVAIg/383/2pYZmmp+lkv" +
        "bHSvHUYVoTbhj+dkJCcJlwsb7lyv3CtXWYM1J2yxmzqK1pN7nV7uzG6TkZ2O745Gk16P19i9zl5nt1HpdFOOVGMP3DPbkSod0kLOjLcn" +
        "H7n1OG2b9BCSJ3sp2lP0cvQ9wZZK23lBEaoZWp/m3ZHq8fxHtDTGFQ75B/gH+U88Ow8oWH7Os4oQvPcrfDAPUDfDeUGVpWlvkyyT8Zzk" +
        "udSosc1kS1Lo7Hx7t9HaCUZzmtVwVLfpqM4243aSvMXHa+O0nzBYe4f2DJVOq9nSmmKNbT9wFTvZkx+59Fq/hSTZpOass/NkuBlvZ357" +
        "73AozPnBDwarcHq6W6k06FPu/Vz6xSDzgou8J56dB4TzAoDXXmTwapg8G6zz0bW/fDboF0bJfqhoKYLM3fuV1Pnup4/dU33uyfV2qzz/" +
        "zhg/plqGc/h9d7/5jTFh5Gqy++PJiMLJY2qJ1tdI76HwpyP1k+aJ99jIyWMyp00qHJ1L+O8cwr1jw/FOuw9qbOm+/m7xjj5vnpLZvlfT" +
        "C5bpbQ3RvwFU08a+Ni3PVu/ms3QNcLn/Zxr2/XCdLxLBLxjgVb4/KMKVT+ne8Avngt6jaAW9h+nR3mO5v9749uMYE6zmlxOmv7q/wBSP" +
        "gwSHPRJdzb+8ZQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAID/hbcWxdtrX6+Kt6Y++eyD69P+" +
        "d2+KX4k3xJtrH37+pbBy8180/gdgt/Hw"
    internal fun selectArc(): ByteArray = java.util.Base64.getDecoder().decode(SELECT_ARC_B64)
    internal fun element7Arc(): ByteArray = java.util.Base64.getDecoder().decode(ELEMENT7_ARC_B64)

    /** an extra character's folder: its files mirror its base's paths below it */
    fun characterDir(modId: String, charId: String) = "nativeWii/roster/$modId/$charId"
    /**
     * The game keeps the name of a file it loads in 64 bytes, copied without a look at its length (0x80729A84), and counts the
     * file's users right behind it (0x80725FCC). With 65 or 66 letters the count is wrong and the file is never let go; from 67 on
     * counting changes the name itself, the game looks for a file that isn't there and the loading screen never ends.
     */
    const val NAME_LETTERS = 63
    const val NAME_BREAKS = 67
    /** so many letters may a mod's id and its character's have together: then no file of a general is too long */
    const val IDS_LETTERS = 21
    private val OWN_PATH = Regex("^(ui|portrait|rom/demo/evp/evp\\d{3}_\\d\\d|rom/jpn/brief/id_brief_b\\w*)\\.arc$", RegexOption.IGNORE_CASE)
    /** is this file of a character's folder loaded by its own path? The others are laid over the general's file and keep its short name */
    private fun byOwnPath(c: Map<String, Any?>, rel: String): Boolean {
        val pl = "pl" + jsText(c["base"]).padStart(3, '0')
        return OWN_PATH.containsMatchIn(rel) ||
            Regex("^rom/(tenka/waza_$pl|[^/]+/(tenka/(tenka|waza_name)_$pl|pause/waza_$pl|result/$pl))\\.arc$", RegexOption.IGNORE_CASE).containsMatchIn(rel) ||      // two players on one general
            (c["own_names"] == true && Regex("^rom/(player/$pl/.+|jpn/msg/m\\d+_$pl|[^/]+/id/msg_m\\d+_$pl)\\.arc$", RegexOption.IGNORE_CASE).containsMatchIn(rel))
    }
    class LongName(val path: String, val letters: Int)
    /** the files of a mod's extra characters whose name is too long for the game, the longest first */
    fun longNames(man: Map<String, Any?>, paths: List<String> = files(man).map { it["path"] as? String ?: "" }): List<LongName> {
        val out = ArrayList<LongName>()
        for (c in chars(man)) {
            val dir = characterDir(jsText(man["id"]), jsText(c["id"])) + "/"
            for (path in paths) {
                val letters = path.length - "nativeWii/".length - ".arc".length       // the game's name: roster\<mod>\<character>\rom\...
                if (letters > NAME_LETTERS && path.startsWith(dir) && byOwnPath(c, path.substring(dir.length))) out.add(LongName(path, letters))
            }
        }
        return out.sortedByDescending { it.letters }
    }
    private fun jsText(v: Any?): String = when (v) { null -> "undefined"; is String -> v; is Number -> jsNum(v.toDouble()); else -> v.toString() }
    @Suppress("UNCHECKED_CAST") private fun files(man: Map<String, Any?>) = (man["files"] as? List<Any?>)?.map { it as? Map<String, Any?> ?: emptyMap() } ?: emptyList()
    @Suppress("UNCHECKED_CAST") private fun chars(man: Map<String, Any?>) = (man["characters"] as? List<Any?>)?.mapNotNull { it as? Map<String, Any?> } ?: emptyList()
    @Suppress("UNCHECKED_CAST") private fun membersOf(f: Map<String, Any?>) = (f["members"] as? List<Any?>)?.map { it as? Map<String, Any?> ?: emptyMap() } ?: emptyList()

    /** the mod whose extra character's file this is, when that mod is in `requires` (a skin); null for any other file */
    fun skinOwner(man: Map<String, Any?>, path: String): String? {
        if (!path.startsWith(ROSTER_DIR)) return null
        val p = path.split('/')
        return if (p.size >= 5 && p[2] != man["id"] && p[2] in strList(man["requires"])) p[2] else null
    }
    /** the mod id the resource names of a mod's characters are made from: the oldest one it had (`former_ids`), so they never change */
    fun namesId(man: Map<String, Any?>): String = strList(man["former_ids"]).firstOrNull() ?: man["id"] as String
    /** a skin with the characters of other mods under the ids they have now (names: old -> new); the same manifest when none is in it */
    private fun repaint(man: Map<String, Any?>, names: Map<String, String>): Map<String, Any?> {
        val fs = files(man); val requires = strList(man["requires"]); val owners = fs.map { skinOwner(man, it["path"] as? String ?: "") }
        fun own(o: String?) = o != null && o in names && names.getValue(o) !in requires
        if (owners.none(::own)) return man
        fun now(x: String) = if (x in owners && own(x)) names.getValue(x) else x
        val out = LinkedHashMap(man); out["requires"] = requires.map(::now)
        (man["made_for"] as? Map<*, *>)?.let { m -> out["made_for"] = m.entries.associate { now(it.key.toString()) to it.value } }
        out["files"] = fs.mapIndexed { i, f -> val o = owners[i]; if (own(o)) LinkedHashMap(f).also { it["path"] = ROSTER_DIR + names.getValue(o!!) + (f["path"] as String).substring(ROSTER_DIR.length + o.length) } else f }
        return out
    }
    /** the mods whose characters a skin changes, as packages to merge it onto: their files as `game` has them */
    fun skinBase(game: Game, man: Map<String, Any?>): List<Package> {
        class Kit { val files = LinkedHashMap<String, ByteArray>(); val list = ArrayList<Map<String, Any?>>() }
        val out = LinkedHashMap<String, Kit>()
        for (f in files(man)) {
            val path = f["path"] as? String ?: ""; val id = skinOwner(man, path) ?: continue; val k = out.getOrPut(id) { Kit() }; val data = game.read(path) ?: continue
            val payload = "payload/${k.list.size}.bin"
            k.files[payload] = data; k.list.add(jo("path" to path, "kind" to "file", "op" to "add", "dst_size" to data.size, "dst_sha1" to sha1Hex(data), "payload" to payload))
        }
        return out.map { (id, k) -> Package(jo("id" to id, "name" to id, "version" to "", "files" to k.list), k.files, "") }
    }
    /** the member names of a character's ui.arc / portrait.arc: roster\<tag>\face, \cg, \name (unique across mods) */
    fun uiTag(modId: String, charId: String): String = sha1Hex("$modId/$charId".toByteArray(Charsets.UTF_8)).take(10)
    /** a character's own resource-name token (`own_names`): 'r' + 4 base-36 digits of its ui tag */
    fun nameTag(modId: String, charId: String): String {
        val s = (uiTag(modId, charId).toLong(16) % (36L * 36 * 36 * 36)).toString(36).padStart(4, '0')
        return "r" + if (s[0] == 'p') "q" + s.substring(1) else s
    }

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
     * An extra character: sources: new disc path -> the disc path it copies; newFiles: files the disc doesn't have (ui.arc,
     * portrait.arc, moveset.toml); characters: the manifest's; langs: a new file -> {language: the file for its players}.
     */
    fun buildPackage(meta: Map<String, Any?>, edits: Map<String, Arc>, game: Game, copies: Boolean = true, log: (String) -> Unit = {},
                     heads: (() -> Map<String, List<HeadRow>>)? = null, extra: Map<String, ByteArray> = emptyMap(),
                     zone: java.time.ZoneId = java.time.ZoneId.systemDefault(), whole: Map<String, () -> ByteArray> = emptyMap(),
                     sources: Map<String, String> = emptyMap(), newFiles: Map<String, ByteArray> = emptyMap(), characters: List<Map<String, Any?>> = emptyList(),
                     langs: Map<String, Map<String, ByteArray>> = emptyMap()): Built {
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
        val pieces = HashMap<String, Arc?>()                              // the disc files that `copy` names
        for (path in edits.keys.sorted()) {
            val mod = edits.getValue(path); val from = sources[path] ?: path
            log("Membandingkan " + path.substringAfterLast('/') + "…")
            if (from != path && game.onDisc(path)) throw IllegalArgumentException("$path: salinan (from $from) tidak boleh menimpa file yang ada di disc")
            if (from == path && path.startsWith(ROSTER_DIR)) throw IllegalArgumentException("$path: file karakter baru harus salinan (from) file disc")
            val od = game.read(from) ?: throw IllegalArgumentException("File asli tidak ada di game: $from")
            val oa = Arc.parse(od)
            val ops = ArrayList<LinkedHashMap<String, Any?>>()
            var prev: Member? = null
            for (m in mod.members) {
                val om = oa.get(m.name, m.type); val th = hex8(m.type)
                if (om != null && om.data.contentEquals(m.data)) { prev = m; continue }
                if (om != null) {
                    val o = jo("member" to m.name, "type" to th, "flags" to m.flags, "op" to "patch", "src_size" to om.size, "src_sha1" to sha1Hex(om.data),
                        "dst_size" to m.size, "dst_sha1" to sha1Hex(m.data), "payload" to putPayload(om.data, m.data, "patch"))
                    ops.add(o); if (from == path && !SoundList.isTableRow(path, m.type)) memberOps.add(MemberOp(path, o, om.flags))      // a character's copy never changes the enemy copies of its base
                } else {
                    val o = jo("member" to m.name, "type" to th, "flags" to m.flags, "op" to "add", "dst_size" to m.size, "dst_sha1" to sha1Hex(m.data))
                    val disc = m.disc
                    if (disc != null) {                                   // a piece of the disc, named and not carried
                        val c = jo("path" to disc.path, "member" to disc.member, "type" to disc.type)
                        if (!equalBytes(discPiece(game, c, pieces), m.data)) throw IllegalArgumentException("${m.name}: ${disc.path} ${disc.member} di disc berbeda")
                        o["copy"] = c
                    } else o["payload"] = putPayload(null, m.data, "add")
                    if (prev != null) o["after"] = prev.name + ":" + hex8(prev.type)
                    ops.add(o)
                }
                prev = m
            }
            val keys = mod.members.map { it.key }.toHashSet()
            for (om in oa.members) {
                if (om.key in keys) continue
                val o = jo("member" to om.name, "type" to hex8(om.type), "op" to "remove", "src_size" to om.size, "src_sha1" to sha1Hex(om.data))
                ops.add(o); if (from == path) memberOps.add(MemberOp(path, o, om.flags))
            }
            if (from != path && ops.isEmpty() && oa.members.isNotEmpty()) {
                // an unchanged copy: one op keeps the file (a no-op patch of its first member), as the Python reference
                val m0 = oa.members[0]; val sh = sha1Hex(m0.data)
                ops.add(jo("member" to m0.name, "type" to hex8(m0.type), "flags" to m0.flags, "op" to "patch", "src_size" to m0.size, "src_sha1" to sh,
                    "dst_size" to m0.size, "dst_sha1" to sh, "payload" to putPayload(m0.data, m0.data, "patch")))
            }
            if (ops.isNotEmpty()) files[path] = jo("path" to path, "kind" to "arc", "orig_size" to od.size, "members" to ops).also { if (from != path) it["from"] = from }
        }
        for (path in newFiles.keys.sorted()) {
            val data = newFiles.getValue(path)
            if (game.onDisc(path)) throw IllegalArgumentException("$path: file baru tidak boleh menimpa file yang ada di disc")
            files[path] = jo("path" to path, "kind" to "file", "op" to "add", "dst_size" to data.size, "dst_sha1" to sha1Hex(data), "payload" to putPayload(null, data, "add"))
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
        class FxCopy(val path: String, val other: String) { var list: String? = null; val effects = ArrayList<String>() }
        val fx = LinkedHashMap<String, FxCopy>()                 // copies that got a changed effect or list of effects
        if (copies && memberOps.isNotEmpty()) {
            log("Mencari salinan member di ARC lain…")
            val tables = heads?.invoke() ?: game.heads(copyCandidates(game)) { i, k -> log("Mencari salinan member… $i/$k") }
            for (mo in memberOps) {
                val o = mo.o
                val type = java.lang.Long.parseLong(o["type"] as String, 16).toInt()
                for ((other, rows) in tables) {
                    if (other == mo.path) continue
                    if (rows.none { it.first == o["member"] && it.second == type && it.third == o["src_size"] }) continue
                    val om = Arc.parse(game.read(other)!!).get(o["member"] as String, type)
                    if (om == null || sha1Hex(om.data) != o["src_sha1"]) continue
                    // a file the mod changes for another reason gets the copy too, unless this very member was changed there on its own
                    val mine = edits[other]?.get(o["member"] as String, type)
                    if (edits.containsKey(other) && (mine == null || !mine.data.contentEquals(om.data))) continue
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
                    if ((type == ArcTypes.ECO || type == ArcTypes.EFL) && o["op"] == "patch") fx.getOrPut("${mo.path}|$other") { FxCopy(mo.path, other) }.let { c -> if (type == ArcTypes.ECO) c.list = o["member"] as String else c.effects.add(o["member"] as String) }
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
        // opponent) gets those too, pictures before its first effect and effects before the list, as the game has them. The same
        // for the pictures and models ADDED for an effect (another character's in its place): without them the opponent crashes
        for (c in fx.values) {
            val path = c.path; val other = c.other; val list = c.list; val mod = edits.getValue(path)
            @Suppress("UNCHECKED_CAST") val fm = files.getValue(other)["members"] as MutableList<LinkedHashMap<String, Any?>>
            @Suppress("UNCHECKED_CAST") val adds = (files.getValue(path)["members"] as List<LinkedHashMap<String, Any?>>).filter { it["op"] == "add" }
            fun listed(y: Map<String, Any?>) = list != null && (y["member"] as String).startsWith("effect\\", ignoreCase = true)
            val need = HashSet<String>()
            for (n in c.effects + adds.filter { listed(it) && it["type"] == hex8(ArcTypes.EFL) }.map { it["member"] as String })
                try { FxEdit.assetsFor(mod.get(n, ArcTypes.EFL)!!.data, mod).forEach { need.add(it.key) } } catch (e: Exception) { /* unreadable: the check of the mod says so */ }
            val give = adds.filter { listed(it) || "${it["member"]}:${it["type"]}" in need }
            if (give.isEmpty()) continue
            val names = Arc.parse(game.read(other)!!).members.mapTo(ArrayList()) { it.key to it.type }
            for (x in give) {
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
        manifest["format"] = "sb3umod"
        manifest["format_version"] = if (files.values.any { f -> membersOf(f).any { it.containsKey("copy") } }) 5 else if (meta["former_ids"] != null) 3
            else if (characters.isNotEmpty() || files.values.any { it.containsKey("from") }) 2 else 1
        manifest["game"] = "S3HJ08"
        manifest.putAll(meta)
        if (characters.isNotEmpty()) manifest["characters"] = characters
        manifest["requires"] = meta["requires"] ?: emptyList<String>()
        manifest["conflicts"] = meta["conflicts"] ?: emptyList<String>()
        manifest["files"] = files.keys.sorted().map { files.getValue(it) }
        for ((path, own) in langs) {
            val f = files[path]
            if (f == null || f["op"] != "add") throw IllegalArgumentException("$path: not a new file of this package")
            f["lang"] = own.entries.associateTo(LinkedHashMap()) { (l, data) -> l to jo("op" to "add", "dst_size" to data.size, "dst_sha1" to sha1Hex(data), "payload" to putPayload(null, data, "add")) }
        }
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

    /** the languages a file entry may have a list of its own for (`lang`), and the entry as it plays in one of them */
    val LANGS = listOf("id", "en", "ja")
    @Suppress("UNCHECKED_CAST")
    fun inLang(f: Map<String, Any?>, lang: String): Map<String, Any?> {
        val own = if (lang in LANGS) (f["lang"] as? Map<String, Any?>)?.get(lang) as? Map<String, Any?> else null
        return if (own == null) f else LinkedHashMap(f).also { it.remove("lang"); it.putAll(own) }
    }
    private val TYPE_RE = Regex("^[0-9a-f]{8}$"); private val SHA1_RE = Regex("^[0-9a-f]{40}$")
    private fun int(v: Any?): Long? = (v as? Number)?.toDouble()?.let { if (it == Math.floor(it) && !it.isInfinite()) it.toLong() else null }
    private fun discPathOk(p: Any?) = p is String && p.startsWith("nativeWii/") && '\\' !in p && p.split('/').none { it.isEmpty() || it == "." || it == ".." }
    private fun points(s: String) = s.codePointCount(0, s.length)

    /** structural errors of a manifest (empty = well formed): the rules of tools/sb3umod/modpkg.py check_manifest */
    fun checkManifest(man: Map<String, Any?>, names: Set<String>?): List<String> {
        val err = ArrayList<String>()
        if (man["format"] != "sb3umod") err.add("format")
        val fv = int(man["format_version"])
        if (fv == null || fv < 1) err.add("format_version")
        else if (fv > FORMAT_VERSION) err.add("format_version $fv lebih baru dari studio ini")
        if (man["game"] != "S3HJ08") err.add("game")
        if (!ID_RE.matches((man["id"] as? String) ?: "")) err.add("id harus [a-z0-9_-]{1,40}")
        for (k in listOf("name", "version", "author")) if ((man[k] as? String).isNullOrEmpty()) err.add("$k kosong")
        for (k in listOf("requires", "conflicts")) if (truthy(man[k]) && (man[k] as? List<*>)?.all { it is String } != true) err.add("$k harus daftar id")
        // a package may be only a texture pack (textures/...): files is then empty
        val list = man["files"] as? List<*>
        if (list == null || (list.isEmpty() && !(names != null && names.any { it.startsWith("textures/") }))) { err.add("files kosong"); return err }
        val files = files(man); val seen = LinkedHashSet<String>()
        for (f in files) {
            val path = f["path"] as? String ?: ""; val where = "file $path"
            if (!discPathOk(path)) err.add("path ${jsText(f["path"])}")
            if (f.containsKey("from")) {
                if (!discPathOk(f["from"]) || f["from"] == path) err.add("$where: from harus path disc lain di bawah nativeWii/")
                if (!path.startsWith(ROSTER_DIR)) err.add("$where: file dengan from harus di bawah $ROSTER_DIR")
            }
            if (path == ROSTER_PATH) err.add("$where: file ini ditulis oleh penerap mod, bukan oleh paket")
            if (path in seen) err.add("$where: tercantum dua kali")
            seen.add(path)
            if (f["kind"] == "arc") {
                val ms = membersOf(f)
                if (ms.isEmpty()) { err.add("$where: members kosong"); continue }
                val keys = HashSet<String>()
                for (m in ms) {
                    for (e in checkOp(m, true, names)) err.add("$where: $e")
                    val k = "${jsText(m["member"])}:${jsText(m["type"])}"
                    if (!keys.add(k)) err.add("$where: member $k tercantum dua kali")
                }
            } else if (f["kind"] == "file") for (e in checkOp(f, false, names)) err.add("$where: $e")
            else err.add("$where: kind harus \"arc\" atau \"file\"")
            if (f.containsKey("lang")) {
                @Suppress("UNCHECKED_CAST") val own = f["lang"] as? Map<String, Any?>
                if (own == null || LANGS.any { own.containsKey(it) && own[it] !is Map<*, *> && own[it] !is List<*> }) { err.add("$where: lang harus {bahasa: isi}"); continue }
                for (l in LANGS) {
                    if (!own.containsKey(l)) continue
                    @Suppress("UNCHECKED_CAST") val o = own[l] as? Map<String, Any?> ?: emptyMap()
                    if (f["kind"] == "arc" && o["members"] !is List<*>) { err.add("$where ($l): members kosong"); continue }
                    for (m in if (f["kind"] == "arc") membersOf(o) else listOf(o)) for (e in checkOp(m, f["kind"] == "arc", names)) err.add("$where ($l): $e")
                }
            }
        }
        val skins = if (man["requires"] is List<*>) files.filter { skinOwner(man, it["path"] as? String ?: "") != null } else emptyList()
        for (f in skins) {
            val where = "file ${f["path"]}"; val ms = membersOf(f)
            if (f["kind"] != "arc" || !(f["path"] as String).endsWith(".arc")) err.add("$where: skin hanya boleh mengubah file ARC karakter")
            else if (ms.any { it["op"] != "add" && it["op"] != "patch" }) err.add("$where: member skin harus op add atau patch")
            else if (fv != null && fv < 4 && ms.any { it["op"] == "patch" }) err.add("format_version harus 4 bila skin berisi patch")
            if (f.containsKey("from") || f.containsKey("orig_size")) err.add("$where: skin tanpa from dan orig_size")
            seen.remove(f["path"])
        }
        err.addAll(checkCharacters(man, seen))
        if ((truthy(man["characters"]) || skins.isNotEmpty() || files.any { it.containsKey("from") }) && fv != null && fv < 2) err.add("format_version harus 2 bila ada characters, from atau skin")
        if (fv != null && fv < 5 && files.any { f -> (listOf<Any?>(f) + ((f["lang"] as? Map<*, *>)?.values ?: emptyList<Any?>())).any { x -> ((x as? Map<*, *>)?.get("members") as? List<*>)?.any { (it as? Map<*, *>)?.containsKey("copy") == true } == true } })
            err.add("format_version harus 5 bila ada copy")
        val requires = strList(man["requires"])
        if (man.containsKey("made_for")) {
            val made = man["made_for"] as? Map<*, *>
            if (made == null || made.any { (k, v) -> k !in requires || v !is String || v.isEmpty() || v.length > 40 }) err.add("made_for harus {id di requires: versi}")
        }
        if (man.containsKey("former_ids")) {
            val ids = man["former_ids"] as? List<*>
            if (ids == null || ids.isEmpty() || ids.size > 4 || ids.toSet().size != ids.size || ids.any { it !is String || !ID_RE.matches(it) || it == man["id"] }) err.add("former_ids harus daftar 1 sampai 4 id lain")
            else if (ids.any { x -> listOf(man["requires"], man["conflicts"]).any { l -> l is List<*> && x in l } }) err.add("id lama tidak boleh ada di requires atau conflicts")
            if (chars(man).isEmpty()) err.add("former_ids hanya untuk mod dengan characters")
            if (fv != null && fv < 3) err.add("format_version harus 3 bila ada former_ids")
        }
        return err
    }

    /** `copy` of an add: the member of the player's own disc that it is, instead of a payload (format 5) */
    private fun checkCopy(o: Map<String, Any?>, member: Boolean): List<String> {
        val c = o["copy"] as? Map<*, *>; val err = ArrayList<String>()
        if (!member || o["op"] != "add") return listOf("copy: hanya untuk add ke dalam ARC")
        if (o.containsKey("payload")) return listOf("copy: menggantikan payload, tidak bersama payload")
        if (c == null || c.keys != setOf("path", "member", "type")) return listOf("copy harus {path, member, type}")
        val name = c["member"] as? String; val type = c["type"] as? String
        if (!discPathOk(c["path"]) || (c["path"] as String).startsWith(ROSTER_DIR)) err.add("copy: path harus path disc di bawah nativeWii/")
        if (name.isNullOrEmpty() || points(name) >= 64 || name.any { it.code > 0xff }) err.add("copy: nama member kosong atau terlalu panjang")
        if (type == null || !TYPE_RE.matches(type)) err.add("copy: type harus 8 digit hex huruf kecil")
        return err
    }
    /** the piece of the player's disc that a `copy` names: its bytes, or null when the disc has no such thing. arcs: a cache */
    fun discPiece(game: Game, c: Map<String, Any?>, arcs: HashMap<String, Arc?>): ByteArray? {
        val path = c["path"] as String
        val a = if (arcs.containsKey(path)) arcs[path] else (if (game.onDisc(path)) game.read(path) else null)?.let { Arc.parse(it) }.also { arcs[path] = it }
        return a?.get(c["member"] as String, (c["type"] as String).toLong(16).toInt())?.data
    }

    private fun checkOp(o: Map<String, Any?>, member: Boolean, names: Set<String>?): List<String> {
        val err = ArrayList<String>(); val op = o["op"]
        if (op !in listOf("patch", "replace", "add") && !(member && op == "remove")) return listOf("op ${jsText(op)}")
        if (member) {
            val name = o["member"] as? String; val type = o["type"] as? String
            if (name.isNullOrEmpty() || points(name) >= 64) err.add("nama member kosong atau terlalu panjang")
            if (type == null || !TYPE_RE.matches(type)) err.add("type harus 8 digit hex huruf kecil")
            if (op != "remove" && int(o["flags"]).let { it == null || it !in 0..7 }) err.add("flags harus 0..7")
        }
        fun sized(k: String) = int(o["${k}_size"]) != null && SHA1_RE.matches(o["${k}_sha1"] as? String ?: "")
        if (op != "add" && !sized("src")) err.add("$op: src_size/src_sha1 kosong")
        if (op != "remove") {
            if (!sized("dst")) err.add("$op: dst_size/dst_sha1 kosong")
            val pl = o["payload"] as? String
            if (o.containsKey("copy")) err.addAll(checkCopy(o, member))
            else if (pl == null || !pl.startsWith("payload/")) err.add("$op: payload kosong")
            else if (names != null && pl !in names) err.add("payload $pl")
            else if (op == "patch" && !pl.endsWith(".vcdiff")) err.add("patch: payload harus .vcdiff")
        }
        if (op == "add" && member && o.containsKey("after") && o["after"] !is String) err.add("add: after harus \"member:type\"")
        return err
    }

    /** `characters`: extra playable characters, each on a base character's moveset (spec rules 2-4) */
    private fun checkCharacters(man: Map<String, Any?>, paths: Set<String>): List<String> {
        val v = man["characters"]
        if (v != null && v !is List<*>) return listOf("characters harus daftar")
        val err = ArrayList<String>(); val modId = man["id"] as? String ?: "?"; val ids = LinkedHashSet<String>()
        for (c0 in v as? List<*> ?: emptyList<Any?>()) {
            val c = c0 as? Map<*, *> ?: emptyMap<String, Any?>(); val cid = c["id"]; val where = "karakter ${Json.stringify(cid)}"
            if (cid !is String || !CHAR_ID_RE.matches(cid)) { err.add("$where: id harus [a-z0-9_]{1,24}"); continue }
            if (!ids.add(cid)) err.add("$where: tercantum dua kali")
            val b = int(c["base"])
            if (b == null || b !in 0 until BASE_COUNT) err.add("$where: base harus id karakter 0..${BASE_COUNT - 1}")
            if (c.containsKey("costume") && int(c["costume"]).let { it != 0L && it != 1L }) err.add("$where: costume harus 0 (file kostum 1 karakter dasar) atau 1 (kostum 2, _2p)")
            val names = c["names"] as? Map<*, *>
            if ((names?.get("en") as? String).isNullOrBlank()) err.add("$where: names.en kosong")
            else if (names!!.values.any { it !is String || points(it) > 40 }) err.add("$where: setiap nama berupa teks maks. 40 karakter")
            if (c.containsKey("voice") && c["voice"] != "base") err.add("$where: voice harus \"base\" (suara sendiri belum didukung)")
            if (c.containsKey("unlock") && c["unlock"] != "always" && c["unlock"] != "with_base") err.add("$where: unlock harus \"always\" atau \"with_base\"")
            if (c.containsKey("group") && ROSTER_GROUPS.none { it.first == c["group"] }) err.add("$where: group harus salah satu dari ${ROSTER_GROUPS.joinToString(", ") { it.first }}")
            if (c.containsKey("element") && c["element"] !in ROSTER_ELEMENTS) err.add("$where: element harus salah satu dari ${ROSTER_ELEMENTS.joinToString(", ")}")
            if (c.containsKey("stats")) {
                val st = c["stats"] as? Map<*, *>; fun n(k: String) = (st?.get(k) as? Number)?.toDouble() ?: Double.NaN
                if (st == null || st.keys != setOf("hp", "attack", "defense") || !(n("hp") in 1000.0..99999.0 && n("attack") in 0.0..2000.0 && n("defense") in 0.0..2000.0))
                    err.add("$where: stats harus {\"hp\": 1000..99999, \"attack\": 0..2000, \"defense\": 0..2000}")
            }
            if (c.containsKey("own_names") && c["own_names"] !is Boolean) err.add("$where: own_names harus true atau false")
            if (c.containsKey("hide_weapon_slots") && (c["hide_weapon_slots"] as? List<*>)?.all { k -> int(k).let { it != null && it in 0..11 } } != true) err.add("$where: hide_weapon_slots harus daftar slot senjata 0..11")
            if (c["weapon_attack"] != null && (c["weapon_attack"] as? List<*>)?.let { l -> l.size in 1..7 && l.all { k -> int(k).let { it != null && it in -1..9999 } } } != true) err.add("$where: weapon_attack harus daftar paling banyak 7 angka (-1..9999)")
            val prefix = characterDir(modId, cid) + "/"; val own = paths.filter { it.startsWith(prefix) }
            if (own.isEmpty()) err.add("$where: tidak ada file di $prefix")
            val pl = "pl" + (b ?: -1).toString().padStart(3, '0')
            for (p in own) {
                val rel = p.substring(prefix.length)
                if (rel == "ui.arc" || rel == "portrait.arc" || rel == "moveset.toml") continue    // moveset.toml: its own moves
                if (!rel.startsWith("rom/")) err.add("$where: $p: harus ui.arc, portrait.arc, moveset.toml atau salinan path disc (rom/...) di foldernya")
                else if (rel.startsWith("rom/player/") && "/$pl" !in rel) err.add("$where: $p: file pemain harus milik karakter dasarnya ($pl)")
            }
        }
        for (p in paths) if (p.startsWith(ROSTER_DIR) && ids.none { p.startsWith(characterDir(modId, it) + "/") }) err.add("file $p: di bawah $ROSTER_DIR tapi bukan milik karakter mod ini")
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

    private fun strList(v: Any?): List<String> = (v as? List<Any?>)?.map { it.toString() } ?: emptyList()

    /**
     * The rules weighed before merging: {id: reason} of the mods that stay off. Base tag "jp" or "id@version"; conflicts
     * from the top of the order down; requires: kept and lower in the order. `packages` lowest priority first.
     */
    fun precheck(packages: List<Package>, baseTag: String = "jp", already: Map<String, String> = emptyMap()): LinkedHashMap<String, String> = weigh(packages, baseTag, already).refused

    /**
     * Skins made for a former id of a character that is on (that id's own package being off): they paint the character
     * under its present id. A mod that is nothing but such a skin comes right above the character when it is below. A
     * former id stands for nothing else in `requires` (modpkg._follow).
     */
    private fun follow(kept: List<Package>): MutableList<Package> {
        val at = kept.withIndex().associate { (i, p) -> p.id to i }; val names = HashMap<String, String>()
        for (p in kept) for (old in strList(p.manifest["former_ids"])) if (old !in at) names[old] = p.id
        val out = ArrayList<Package>(); val above = HashMap<String, ArrayList<Package>>()
        kept.forEachIndexed { i, p ->
            val man = repaint(p.manifest, names); val q = if (man === p.manifest) p else Package(man, p.files, p.sha256)
            val owners = files(man).map { skinOwner(man, it["path"] as? String ?: "") }.distinct()
            if (q !== p && owners.size == 1 && (at[owners[0]] ?: -1) > i) above.getOrPut(owners[0]!!) { ArrayList() }.add(q) else out.add(q)
            above[p.id]?.let { out.addAll(it) }
        }
        return out
    }
    private class Weighed(val refused: LinkedHashMap<String, String>, val kept: List<Package>)
    /** precheck's answer, and the packages that stay on in the order they are merged (follow) */
    private fun weigh(packages: List<Package>, baseTag: String, already: Map<String, String>): Weighed {
        val refused = LinkedHashMap(already); val baseId = baseTag.split('@')[0]
        for (p in packages) {
            val m = p.manifest; val id = m["id"] as String
            if (refused.containsKey(id)) continue
            @Suppress("UNCHECKED_CAST") val b = m["bases"] as? Map<String, Any?> ?: emptyMap()
            val tested = strList(b["tested"])
            if (b["any"] == false && baseTag !in tested && baseId !in tested) refused[id] = "hanya untuk: " + tested.joinToString(", ")
        }
        var kept: MutableList<Package> = ArrayList()
        fun ids(m: Map<String, Any?>) = listOf(m["id"] as String) + strList(m["former_ids"])
        for (i in packages.indices.reversed()) {
            val m = packages[i].manifest
            if (refused.containsKey(m["id"])) continue
            val clash = kept.firstOrNull { k -> strList(m["conflicts"]).contains(k.manifest["id"]) || strList(k.manifest["conflicts"]).contains(m["id"]) || ids(m).any { it in ids(k.manifest) } }
            if (clash != null) refused[m["id"] as String] = "tidak bisa aktif bersama " + clash.manifest["name"] else kept.add(0, packages[i])
        }
        kept = follow(kept)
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
        return Weighed(refused, kept)
    }

    private class Op(val op: String, val name: String, val type: Int, val flags: Int, val after: String?, val data: ByteArray?)
    private class FileOps(val kind: String, val data: ByteArray? = null, val ops: List<Op> = emptyList(), val from: String? = null)

    /** where a member the base lacks goes: after `after`, else after its neighbour in the original, else last/first */
    private fun insertAt(arc: Arc, orig: Arc?, o: Op): Int {
        if (o.after != null) { val k = arc.members.indexOfFirst { it.key == o.after }; if (k >= 0) return k + 1 }
        val i = if (o.op == "add" || orig == null) -1 else orig.find(o.name, o.type)
        for (j in i - 1 downTo 0) { val k = arc.find(orig!!.members[j].name, orig.members[j].type); if (k >= 0) return k + 1 }
        return if (o.op == "add" || i < 0) arc.members.size else 0
    }

    /** createDisc: a file the disc lacks outside nativeWii/roster/ (what a Riivolution export needs to know); characters: the active mods' extra characters, `mod` = the mod's id */
    class Applied(val files: LinkedHashMap<String, ByteArray>, val create: Boolean, val refused: List<Pair<String, String>>, val kept: List<String>,
                  val createDisc: Boolean, val characters: List<Map<String, Any?>>)
    private class Active(val pkg: Package, val ops: Map<String, FileOps>)

    /** the spec's merge of packages (lowest priority first) onto a base: `base(path)` = the translation patch's file or null; lang: the player's language */
    fun applyPackages(game: Game, packages: List<Package>, base: (String) -> ByteArray? = { null }, baseTag: String = "jp", lang: String = ""): Applied {
        val failed = LinkedHashMap<String, String>()
        var w: Weighed; var active: MutableList<Active>
        while (true) {
            w = weigh(packages, baseTag, failed)
            active = ArrayList()
            var again = false
            for (pkg in w.kept) {
                try { active.add(Active(pkg, resolveOps(game, pkg, active, lang))) } catch (e: IllegalArgumentException) { failed[pkg.id] = e.message ?: ""; again = true; break }
            }
            if (!again) break
        }
        val paths = active.flatMap { it.ops.keys }.toSortedSet().toList()
        val files = LinkedHashMap<String, ByteArray>()
        var create = false; var createDisc = false
        for (path in paths) {
            // a copy starts from its source as the base has it (a translation's version of the base character's file); its
            // ops were checked against the source's original
            val from = active.firstNotNullOfOrNull { it.ops[path]?.from } ?: path
            val fromBase = base(from); val od = game.read(from)
            if (from != path) create = true
            var current = fromBase ?: od
            var arc: Arc? = null; var orig: Arc? = null
            for (a in active) {
                val e = a.ops[path] ?: continue
                if (e.kind == "file") { current = e.data; arc = null; if (od == null && fromBase == null) { create = true; if (!path.startsWith(ROSTER_DIR)) createDisc = true }; continue }
                if (arc == null) arc = Arc.parse(current!!)
                if (orig == null && od != null) orig = Arc.parse(od)
                for (o in e.ops) {
                    val i = arc.find(o.name, o.type)
                    if (o.op == "remove") { if (i >= 0) arc.members.removeAt(i) }
                    else if (i >= 0) arc.members[i].setData(o.data!!, o.flags)
                    else arc.members.add(insertAt(arc, orig, o), Member(o.name, o.type, o.flags, data = o.data))
                }
            }
            files[path] = arc?.build() ?: current!!
        }
        rosterToml(active.map { it.pkg.manifest })?.let { files[ROSTER_PATH] = it; files[SELECT_ARC_PATH] = selectArc(); files[ELEMENT7_ARC_PATH] = element7Arc(); create = true }
        return Applied(files, create, w.refused.entries.map { it.key to it.value }, active.map { it.pkg.id }, createDisc,
            active.flatMap { a -> chars(a.pkg.manifest).map { c -> LinkedHashMap(c).also { it["mod"] = a.pkg.id } } })
    }

    /** a TOML float as Python's repr(float(v)) writes it: 330 -> 330.0 */
    private fun tomlFloat(v: Any?): String { val d = (v as Number).toDouble(); return if (d == Math.floor(d)) jsFixed(d, 1) else jsNum(d) }
    private fun tomlStr(v: Any?) = "\"" + jsText(v).replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /**
     * The runtime's list of extra characters (nativeWii/roster/roster.toml) from the applied mods' manifests, lowest
     * priority first: the select pages' groups, then one [[character]] each. null when no mod has one. Byte for byte the
     * text of tools/sb3umod/modpkg.py roster_toml.
     */
    fun rosterToml(manifests: List<Map<String, Any?>>): ByteArray? {
        val out = arrayListOf("# Extra playable characters of the active mods (written by the mod applier; docs/sb3umod-spec.md).", "format = 1", "base_title = ${tomlStr(ROSTER_BASE_TITLE)}", "")
        for ((g, title) in ROSTER_GROUPS) out.addAll(listOf("[[group]]", "id = ${tomlStr(g)}", "title = ${tomlStr(title)}", ""))
        var n = 0
        for (m in manifests) {
            val paths = files(m).map { it["path"] as String }; val id = m["id"] as String
            for (c in chars(m)) {
                val cid = c["id"] as String; val prefix = characterDir(id, cid) + "/"; val names = c["names"] as? Map<*, *> ?: emptyMap<String, Any?>()
                fun or(v: Any?, other: Any?) = if (truthy(v)) v else other
                val files = paths.filter { it.startsWith(prefix) }.map { it.substring(prefix.length) }.sorted()
                out.addAll(listOf("[[character]]", "key = ${tomlStr("$id/$cid")}", "mod_version = ${tomlStr(m["version"])}",
                    "base = ${(c["base"] as Number).toInt()}", "costume = ${(c["costume"] as? Number)?.toInt() ?: 1}",
                    "name_en = ${tomlStr(or(names["en"], ""))}", "name_id = ${tomlStr(if (names.containsKey("id")) names["id"] else or(names["en"], ""))}",
                    "name_ja = ${tomlStr(or(names["ja"], ""))}", "unlock = ${tomlStr(or(c["unlock"], "always"))}", "group = ${tomlStr(or(c["group"], "mod"))}"))
                if (truthy(c["element"])) out.add("element = ${tomlStr(c["element"])}")
                (c["stats"] as? Map<*, *>)?.let { out.add("stats = [${(it["hp"] as Number).toInt()}, ${tomlFloat(it["attack"])}, ${tomlFloat(it["defense"])}]") }
                out.add("ui_tag = ${tomlStr(uiTag(namesId(m), cid))}")
                if (c["own_names"] == true) out.add("name_tag = ${tomlStr(nameTag(namesId(m), cid))}")
                for (k in listOf("hide_weapon_slots", "weapon_attack")) (c[k] as? List<*>)?.takeIf { it.isNotEmpty() }?.let { l -> out.add("$k = [${l.joinToString(", ") { jsText(it) }}]") }
                out.addAll(listOf("dir = ${tomlStr("/" + prefix.dropLast(1))}", "files = [" + files.joinToString(", ") { tomlStr(it) } + "]", ""))
                n++
            }
        }
        return if (n > 0) (out.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8) else null
    }

    /** the members of a character's ARC as its own package makes them from the original disc: what a skin's patch is measured against */
    private fun ownMembers(game: Game, path: String, made: FileOps): (String, Int) -> ByteArray? {
        val arc = try { Arc.parse(if (made.kind == "file") made.data!! else game.read(made.from ?: path)!!) } catch (e: RuntimeException) { null }      // no ARC: the skin doesn't fit
        return { name, type -> val o = if (made.kind == "arc") made.ops.firstOrNull { it.name == name && it.type == type } else null; if (o != null) o.data else arc?.get(name, type)?.data }
    }
    /** why a skin's difference doesn't fit the character that is on, and which of the two is the older one */
    private fun otherVersion(man: Map<String, Any?>, char: Map<String, Any?>): String {
        val made = (man["made_for"] as? Map<*, *>)?.get(char["id"]) as? String; val now = char["version"] as? String; val id = char["id"]
        if (made.isNullOrEmpty() || now.isNullOrEmpty() || made == now) return "berbeda di mod $id (skin ini untuk versi lainnya)"
        return "dibuat untuk $id $made, dan berbeda di versi $now: " + if (olderVersion(now, made)) "perbarui $id" else "skin ini perlu diperbarui"
    }
    /** '1.9' is older than '1.10': numeric parts compared as numbers, the rest as text (modpkg.version_key) */
    internal fun olderVersion(a: String, b: String): Boolean {
        val x = a.split('.', '-', '+'); val y = b.split('.', '-', '+'); val digits = Regex("\\d+")
        for (i in 0 until minOf(x.size, y.size)) {
            if (x[i] == y[i]) continue
            val p = digits.matches(x[i]); val q = digits.matches(y[i])
            if (p && q) { val c = java.math.BigInteger(x[i]).compareTo(java.math.BigInteger(y[i])); if (c != 0) return c < 0 } else return if (p != q) p else x[i] < y[i]
        }
        return x.size < y.size
    }

    private fun resolveOps(game: Game, pkg: Package, below: List<Active>, lang: String): Map<String, FileOps> {
        val out = LinkedHashMap<String, FileOps>(); val arcs = HashMap<String, Arc?>(); val man = pkg.manifest
        fun same(d: ByteArray?, o: Map<String, Any?>, k: String) = d != null && d.size.toLong() == int(o["${k}_size"]) && sha1Hex(d) == o["${k}_sha1"]
        fun result(o: Map<String, Any?>, src: ByteArray?, what: String): ByteArray? {
            if (o.containsKey("copy")) {                                  // a piece of the disc itself
                @Suppress("UNCHECKED_CAST") val c = o["copy"] as Map<String, Any?>; val d = discPiece(game, c, arcs)
                if (!same(d, o, "dst")) throw IllegalArgumentException("$what: ${c["path"]} ${c["member"]}:${c["type"]} tidak ada di disc, atau berbeda dari disc asli")
                return d
            }
            if (o["op"] != "add") {
                if (src == null) throw IllegalArgumentException("$what: tidak ada di disc asli")
                if (!same(src, o, "src")) throw IllegalArgumentException("$what: berbeda dari disc asli")
            }
            if (o["op"] == "remove") return null
            val pl = pkg.files[o["payload"]] ?: throw IllegalArgumentException("$what: payload ${o["payload"]} tidak ada")
            val res = if (o["op"] == "patch") Vcdiff.decode(src!!, pl, int(o["dst_size"])?.toInt() ?: -1) else pl
            if (!same(res, o, "dst")) throw IllegalArgumentException("$what: hasil tidak cocok")
            return res
        }
        fun typeOf(m: Map<String, Any?>) = (m["type"] as String).toLong(16).toInt()
        fun flags(m: Map<String, Any?>) = int(m["flags"])?.toInt() ?: 0
        for (whole in files(man)) {
            val f = inLang(whole, lang); val path = f["path"] as String; val from = f["from"] as? String ?: path; val name = path.substringAfterLast('/'); val owner = skinOwner(man, path)
            if (owner != null) {                                          // a skin: members into an ARC of a character lower in the order
                val char = below.firstOrNull { it.pkg.id == owner && path in it.ops } ?: throw IllegalArgumentException("$name: tidak ada di mod $owner (skin ini untuk versi lainnya)")
                val own = if (membersOf(f).any { it["op"] == "patch" }) ownMembers(game, path, char.ops.getValue(path)) else null
                out[path] = FileOps("arc", ops = membersOf(f).map { m ->
                    val member = m["member"] as String; val src = if (m["op"] == "patch") own!!(member, typeOf(m)) else null
                    if (m["op"] == "patch" && !same(src, m, "src")) throw IllegalArgumentException("$name $member: ${otherVersion(man, char.pkg.manifest)}")
                    Op("add", member, typeOf(m), flags(m), m["after"] as? String, result(m, src, "$name $member"))
                })
                continue
            }
            if (f["from"] != null && game.onDisc(path)) throw IllegalArgumentException("$name: salinan (from) tidak boleh menimpa file yang ada di disc")
            val od = game.read(from); val orig = int(f["orig_size"])
            if (orig != null && orig >= 0 && (od == null || od.size.toLong() != orig)) throw IllegalArgumentException("$name: bukan file disc asli (ukuran berbeda)")
            if (f["kind"] == "file") { out[path] = FileOps("file", result(f, if (f["op"] == "add") null else od, name)); continue }
            if (od == null) throw IllegalArgumentException("$name: tidak ada di disc asli")
            val oa = arcs[from] ?: Arc.parse(od).also { arcs[from] = it }
            out[path] = FileOps("arc", ops = membersOf(f).map { m ->
                val member = m["member"] as String
                Op(m["op"] as String, member, typeOf(m), flags(m), m["after"] as? String, result(m, oa.get(member, typeOf(m))?.data, "$name $member"))
            }, from = f["from"] as? String)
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

    /** a zip for Dolphin's Load/Riivolution/: riivolution/zz_sb3umods.xml + sb3umods/<below nativeWii>. Extra characters are left out: only SB3Utage's runtime can show them */
    fun riivolutionZip(files: Map<String, ByteArray>, create: Boolean = false, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): ByteArray {
        val z = ArrayList<Fflate.ZipEntry>()
        z.add(Fflate.ZipEntry("riivolution/zz_sb3umods.xml", riivolutionXml(create).toByteArray(Charsets.UTF_8), 6, MTIME))
        for ((p, d) in files) if (!p.startsWith(ROSTER_DIR)) z.add(Fflate.ZipEntry("sb3umods/" + p.substring("nativeWii/".length), d, if (SoundList.isSoundPath(p)) 0 else 1, MTIME))
        return Fflate.zip(z, zone)
    }
}
