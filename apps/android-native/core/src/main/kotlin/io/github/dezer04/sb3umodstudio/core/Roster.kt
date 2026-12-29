// Extra playable characters, the parts "Buat Karakter" needs (port of roster.js): the generals, the pictures of the select
// screen (ui.arc: the 72x72 face; portrait.arc: portrait, name card and the names the game shows elsewhere) and their
// previews. Laid out like the game's own select art; nothing of the player's disc goes into a package.
package io.github.dezer04.sb3umodstudio.core

/** one of the game's 30 generals; note: weapon and style */
class Base(val id: Int, val name: String, val note: String) { val pl = "pl" + id.toString().padStart(3, '0') }

object Roster {
    val BASES = listOf(
        Base(0, "Date Masamune", "enam pedang, cepat, petir"),
        Base(1, "Sanada Yukimura", "dua tombak, api, menerjang"),
        Base(2, "Ishida Mitsunari", "satu pedang (iai), sangat cepat"),
        Base(3, "Tokugawa Ieyasu", "tinju, jarak dekat"),
        Base(4, "Saika Magoichi", "senapan, jarak jauh"),
        Base(5, "Kuroda Kanbei", "bola besi berantai, berat"),
        Base(6, "Maeda Keiji", "pedang besar (nodachi), sapuan lebar"),
        Base(7, "Tsuruhime", "busur, jarak jauh"),
        Base(8, "Fuma Kotaro", "pisau ninja, teleport"),
        Base(9, "Chosokabe Motochika", "tombak jangkar, berat, api"),
        Base(10, "Otani Yoshitsugu", "bola sihir melayang, jarak jauh"),
        Base(11, "Shimazu Yoshihiro", "pedang raksasa, lambat dan kuat"),
        Base(12, "Oichi", "tangan kegelapan, sihir"),
        Base(13, "Mori Motonari", "pisau cincin, cahaya"),
        Base(14, "Honda Tadakatsu", "tombak bor, terbang"),
        Base(15, "Oda Nobunaga", "pedang dan senapan"),
        Base(16, "Tachibana Muneshige", "pedang, petir"),
        Base(17, "Kobayakawa Hideaki", "panci besar, berat"),
        Base(18, "Mogami Yoshiaki", "pedang tipis, lincah"),
        Base(19, "Tenkai", "dua sabit"),
        Base(20, "Uesugi Kenshin", "satu pedang (iai), es"),
        Base(21, "Kasuga", "kunai, ninja, cepat"),
        Base(22, "Sarutobi Sasuke", "dua shuriken besar, ninja"),
        Base(23, "Katakura Kojuro", "satu pedang"),
        Base(24, "Matsu", "naginata, busur, hewan"),
        Base(25, "Maeda Toshiie", "tombak trisula"),
        Base(26, "Hojo Ujimasa", "tombak"),
        Base(27, "Takeda Shingen", "kapak perang besar, berat"),
        Base(28, "Matsunaga Hisahide", "pedang, ledakan"),
        Base(29, "Otomo Sorin", "senjata salib, memanggil Zabiel"),
    )
    val SIZES: Map<String, Pair<Int, Int>> = linkedMapOf("face" to (72 to 72), "cg" to (512 to 512), "name" to (512 to 64), "army" to (128 to 32), "kamon" to (256 to 256),
        "cp_name_pl" to (128 to 64), "cp_face_msg" to (128 to 64), "cp_face" to (128 to 128), "name128" to (128 to 64), "cp_name_army" to (256 to 128), "evp" to (128 to 256))
    /** portrait.arc's optional pictures: the army label and crest, the battle dialog's name plate and face, the HUD face, and the name on the duel's opening banner (evp) */
    val PORTRAIT_EXTRA = listOf("army", "kamon", "cp_name_pl", "cp_face_msg", "cp_face", "name128", "cp_name_army", "evp")
    /** nine-piece portrait: visible = 36..476 x 36..426 */
    val CG_COLS = intArrayOf(36, 68, 444, 476); val CG_ROWS = intArrayOf(36, 76, 326, 426)
    /** the name card's visible window in its 512x64 texture, and where it sits over the portrait window */
    val NAME_WIN = intArrayOf(96, 0, 416, 64); val NAME_AT = intArrayOf(60, 243)
    /** the select grid: cell centre (x, y) and the atlas place (u, v) of each cell */
    val GRID = listOf(
        intArrayOf(-60, -163, 288, 72), intArrayOf(0, -163, 72, 144), intArrayOf(60, -163, 0, 144), intArrayOf(-30, -136, 432, 72), intArrayOf(30, -136, 144, 72),
        intArrayOf(-60, -109, 216, 72), intArrayOf(0, -109, 360, 144), intArrayOf(60, -109, 72, 72), intArrayOf(-30, -82, 72, 288), intArrayOf(30, -82, 288, 144),
        intArrayOf(-60, -55, 144, 144), intArrayOf(0, -55, 0, 288), intArrayOf(60, -55, 216, 144), intArrayOf(-30, -28, 72, 216), intArrayOf(30, -28, 144, 216),
        intArrayOf(0, -1, 144, 288), intArrayOf(-30, 26, 144, 0), intArrayOf(30, 26, 216, 0), intArrayOf(-60, 53, 72, 0), intArrayOf(0, 53, 432, 0), intArrayOf(60, 53, 0, 0),
        intArrayOf(-30, 80, 360, 0), intArrayOf(30, 80, 0, 72), intArrayOf(-60, 107, 432, 216), intArrayOf(0, 107, 288, 0), intArrayOf(60, 107, 432, 144),
        intArrayOf(-30, 134, 216, 216), intArrayOf(30, 134, 0, 216), intArrayOf(-60, 161, 288, 216), intArrayOf(0, 161, 360, 72), intArrayOf(60, 161, 360, 216))
    const val RANDOM_CELL = 15
    /** where the select art of the player's own disc lives (previews only; never in a package) */
    const val ATLAS_PATH = "nativeWii/rom/jpn/select/c_common.arc"
    const val ATLAS_MEMBER = "id\\texture\\jpn\\charasele_00\\charasele_00_003_ID_HQ"
    /** the atlas tile of a base's face (slot == id) */
    fun faceUV(base: Int) = base % 7 * 72 to base / 7 * 72

    /** while a character is made, its copies of its general's files are read at nativeWii/roster/@/<key>/<path below nativeWii> */
    fun workDir(key: String) = "${Sb3umod.ROSTER_DIR}@/$key/"
    private val MODEL = Regex("_model(_2p)?\\.arc$"); private val WEP = Regex("_wep\\d\\d(_2p)?\\.arc$"); private val CLOSE = Regex("_ev_(face|hand)(_2p)?\\.arc$")
    private val FIRST = Regex("_(model|wep\\d\\d|ev_face|ev_hand)\\.arc$")
    /** the base's files a character can copy, as paths below nativeWii/: costume 1 = the _2p files, 0 = the costume-1 model, weapons and close-ups */
    fun sources(game: Game, base: Int, costume: Int = 1): List<String> {
        val pl = BASES[base].pl; val nnn = pl.substring(2); val dir = "rom/player/$pl/"; val out = ArrayList<Pair<String, Int>>()
        for ((n, isDir) in game.list("nativeWii/$dir")) {
            if (isDir || !n.endsWith(".arc")) continue
            val two = n.endsWith("_2p.arc")
            if (if (costume == 1) two else !two && FIRST.containsMatchIn(n))
                out.add(dir + n to if (MODEL.containsMatchIn(n)) 0 else if (WEP.containsMatchIn(n)) 1 else if (CLOSE.containsMatchIn(n)) 2 else 3)
        }
        for (rel in listOf("rom/jpn/result/$pl.arc", "rom/jpn/id/friend_$nnn.arc", "rom/jpn/pause/friend_$nnn.arc", "rom/jpn/common/pl_face/$pl.arc", "rom/quest/id/idPackPl$nnn.arc"))
            if (game.onDisc("nativeWii/$rel")) out.add(rel to 4)
        return out.sortedBy { it.second }.map { it.first }
    }
    /** the game reads a character's working copies as its base's original files */
    fun alias(game: Game, key: String, base: Int, costume: Int) {
        game.dropAliases(workDir(key))
        for (rel in sources(game, base, costume)) game.alias(workDir(key) + rel, "nativeWii/$rel")
    }

    // ------------------------------------------------------------------------------------------------ select art
    // the grid face's diamond, as the game's own faces in the atlas: 72 wide, 64 tall (rows 4..68), transparent corners
    private const val CX = 35.5; private const val CY = 36.0; private const val RX = 36.0; private const val RY = 32.0
    fun diamondMask(rgba: ByteArray, w: Int = 72, h: Int = 72): ByteArray {
        val out = rgba.copyOf()
        for (y in 0 until h) for (x in 0 until w) {
            val d = Math.abs(x - CX) / RX + Math.abs(y - CY) / RY; val k = maxOf(0.0, minOf(1.0, (1 - d) * RY + 0.5)); val o = (y * w + x) * 4 + 3
            out[o] = JsMath.roundI(out.u8(o) * k).toByte()
        }
        return out
    }
    private fun diamondOutline(img: Rgba, ox: Int, oy: Int, colour: IntArray, grow: Int = 0, thick: Int = 1) {
        val rx = RX + grow; val ry = RY + grow
        for (i in 0..(rx * 2).toInt()) {
            val t = i / (rx * 2); val x = CX - rx + i; val dy = ry * (1 - Math.abs(2 * t - 1))
            for (y in doubleArrayOf(CY - dy, CY + dy)) fill(img, JsMath.roundI(ox + x), JsMath.roundI(oy + y), thick, thick, colour)
        }
    }

    /** one TEX member in the game's layout, RGB5A3 (soft edges), one level */
    fun selectTex(name: String, rgba: ByteArray, w: Int, h: Int) = Tex.build(name, Fmt.RGB5A3, w, h, 1, Tex.encodeLevel(rgba, w, h, Fmt.RGB5A3))
    /** rPlParam (game.arc's actorParam\plNNN\plNNN) */
    const val PARAM_TYPE = 0x0b52347d
    private fun artArc(tag: String, parts: List<Pair<String, Rgba?>>): ByteArray = Arc(7, parts.mapTo(ArrayList()) { (part, img) ->
        val (w, h) = SIZES.getValue(part)
        if (img == null || img.w != w || img.h != h) throw IllegalArgumentException("$part: ${if (img != null) "${img.w}×${img.h}" else "-"}, harus ${w}×$h")
        Member("roster\\$tag\\$part", ArcTypes.TEX, 2, data = selectTex("${tag}_$part", img.rgba, w, h))
    }).build()
    /** ui.arc and portrait.arc of a character's art (part -> picture); portrait.arc only with a portrait and a name card */
    fun selectArcs(tag: String, art: Map<String, Rgba?>): LinkedHashMap<String, ByteArray> {
        val out = linkedMapOf("ui.arc" to artArc(tag, listOf("face" to art["face"])))
        if (art["cg"] != null && art["name"] != null) out["portrait.arc"] = artArc(tag, listOf("cg" to art["cg"], "name" to art["name"]) + PORTRAIT_EXTRA.filter { art[it] != null }.map { it to art[it] })
        return out
    }

    /** spec rule 5: ui.arc holds exactly roster\<tag>\face, portrait.arc \cg and \name and, optionally, the other pictures. files: the package's -> errors */
    @Suppress("UNCHECKED_CAST")
    fun checkArt(man: Map<String, Any?>, files: Map<String, ByteArray>): List<String> {
        val err = ArrayList<String>()
        for (c in man["characters"] as? List<Map<String, Any?>> ?: emptyList()) {
            val id = c["id"] as String; val dir = Sb3umod.characterDir(man["id"] as String, id) + "/"; val tag = Sb3umod.uiTag(Sb3umod.namesId(man), id)
            for ((file, need, may) in listOf(Triple("ui.arc", listOf("face"), emptyList()), Triple("portrait.arc", listOf("cg", "name"), PORTRAIT_EXTRA + "param"))) {
                val f = (man["files"] as List<Map<String, Any?>>).firstOrNull { it["path"] == dir + file }; val where = "karakter $id: $file"
                if (f == null) { if (file == "ui.arc") err.add("$where tidak ada"); continue }
                if (f["kind"] != "file" || f["op"] != "add") { err.add("$where: harus kind \"file\", op \"add\""); continue }
                for ((lang, own) in listOf("" to f) + (f["lang"] as? Map<String, Map<String, Any?>> ?: emptyMap()).map { it.key to it.value }) {
                    val arc = try { Arc.parse(files[own["payload"]]!!) } catch (e: Exception) { err.add("$where${if (lang.isNotEmpty()) " ($lang)" else ""}: bukan ARC (${e.message})"); continue }
                    fun nm(p: String) = "roster\\$tag\\$p"
                    val names = arc.members.map { it.name }.sorted(); val exp = need.map(::nm).sorted(); val want = need + may.filter { nm(it) in names }
                    if (!exp.all { it in names } || names.size != want.size) {
                        err.add("$where: member harus ${exp.joinToString(", ")}${if (may.isNotEmpty()) " (boleh juga ${may.joinToString(", ") { nm(it) }})" else ""} (ada ${names.joinToString(", ").ifEmpty { "tidak ada" }})"); continue
                    }
                    for (part in want) {
                        if (part == "param") {
                            val d = arc.get(nm("param"), PARAM_TYPE)?.data
                            if (d == null || d.size < 8 || d.u8(1) != 0x53 || d.u8(2) != 0x46 || d.u8(3) != 0x58) err.add("$where: param bukan rPlParam (XFS, type 0b52347d)")
                            continue
                        }
                        val m = arc.get(nm(part), ArcTypes.TEX); val (w, h) = SIZES.getValue(part)
                        if (m == null) { err.add("$where: $part bukan TEX"); continue }
                        try { val t = Tex.parse(m.data); if (t.width != w || t.height != h) err.add("$where: $part ${t.width}×${t.height}, harus ${w}×$h") } catch (e: Exception) { err.add("$where: $part: ${e.message}") }
                    }
                }
            }
        }
        return err
    }

    /** a TEX member (with its PLT for palette textures) of an ARC, or null */
    fun picture(arcBytes: ByteArray, member: String): Rgba? { val a = Arc.parse(arcBytes); val t = a.get(member, ArcTypes.TEX) ?: return null; return Tex.rgba(t.data, a.get(member, ArcTypes.PLT)?.data) }

    // ------------------------------------------------------------------------------------------------ pictures (RGBA)
    fun blank(w: Int, h: Int) = Rgba(ByteArray(w * h * 4), w, h)
    /** src (x, y, w, h) over dst at (dx, dy), alpha blended */
    fun blit(dst: Rgba, src: Rgba, sx: Int, sy: Int, w: Int, h: Int, dx: Int, dy: Int, alpha: Double = 1.0): Rgba {
        for (y in 0 until h) {
            val ty = dy + y; val fy = sy + y
            if (ty < 0 || ty >= dst.h || fy < 0 || fy >= src.h) continue
            for (x in 0 until w) {
                val tx = dx + x; val fx = sx + x
                if (tx < 0 || tx >= dst.w || fx < 0 || fx >= src.w) continue
                val s = (fy * src.w + fx) * 4; val d = (ty * dst.w + tx) * 4; val a = src.rgba.u8(s + 3) / 255.0 * alpha
                if (a <= 0) continue
                val da = dst.rgba.u8(d + 3) / 255.0; val oa = a + da * (1 - a)
                for (c in 0 until 3) dst.rgba[d + c] = JsMath.roundI((src.rgba.u8(s + c) * a + dst.rgba.u8(d + c) * da * (1 - a)) / oa).toByte()
                dst.rgba[d + 3] = JsMath.roundI(oa * 255).toByte()
            }
        }
        return dst
    }
    private fun fill(img: Rgba, x0: Int, y0: Int, w: Int, h: Int, c: IntArray) {
        for (y in maxOf(0, y0) until minOf(img.h, y0 + h)) for (x in maxOf(0, x0) until minOf(img.w, x0 + w)) { val o = (y * img.w + x) * 4; for (k in 0 until 4) img.rgba[o + k] = c[k].toByte() }
    }
    /** the select grid as the game shows a mod page (192 x 400): the character's face in cell 0, the other cells with the game's "?" tile (from the atlas when given), the cursor on it */
    fun gridPreview(face: Rgba?, atlas: Rgba? = null, cell: Int = 0): Rgba {
        val img = blank(192, 400); val ox = 192 / 2 - 36; val oy = 400 / 2 - 36
        GRID.forEachIndexed { c, (x, y) ->
            if (c == cell && face != null) blit(img, face, 0, 0, 72, 72, ox + x, oy + y)
            else if (atlas != null) blit(img, atlas, GRID[RANDOM_CELL][2], GRID[RANDOM_CELL][3], 72, 72, ox + x, oy + y, if (c == RANDOM_CELL) 1.0 else 0.7)
            else blit(img, Rgba(diamondMask(ByteArray(72 * 72 * 4) { 90 }), 72, 72), 0, 0, 72, 72, ox + x, oy + y, 0.6)
        }
        val (cx, cy) = GRID[cell]
        diamondOutline(img, ox + cx, oy + cy, intArrayOf(255, 196, 40, 255), 2, 2)
        return img
    }
    /** the big portrait as the select screen shows it: the visible 440x390 window with the name card over it */
    fun portraitPreview(cg: Rgba?, name: Rgba?): Rgba {
        val w = CG_COLS[3] - CG_COLS[0]; val h = CG_ROWS[3] - CG_ROWS[0]; val img = blank(w, h)
        if (cg != null) blit(img, cg, CG_COLS[0], CG_ROWS[0], w, h, 0, 0)
        if (name != null) blit(img, name, NAME_WIN[0], NAME_WIN[1], NAME_WIN[2] - NAME_WIN[0], NAME_WIN[3] - NAME_WIN[1], NAME_AT[0], NAME_AT[1])
        return img
    }
}
