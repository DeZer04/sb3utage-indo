// The character creator's logic ("Buat Karakter", port of charcore.js, which explains what the engine does with every
// file): a character made from one of the game's generals. It plays with the general's own moves and brings its own name,
// colours, model, weapon, pictures and strength.
//  - A Draft is what the player chose; DraftStore (Drafts.kt) keeps it and it can be continued later.
//  - readBase() reads what the pages need from the player's own disc; build() makes the .sb3umod; checkDraft() and
//    checkBuilt() say in plain words what is missing or not right.
//  - The package holds only differences to the game's files and the player's own pictures; ownWork() proves it.
package io.github.dezer04.sb3umodstudio.core

data class PartColour(val on: Boolean = false, val hue: Double = 0.0, val sat: Double = 1.0, val v: Double = 1.0, val keepSkin: Boolean = true)
/** an own model or weapon; add: on top of the general's body; glb null: the file isn't there any more */
class OwnFile(val file: String, val glb: ByteArray?, val bright: Boolean = false, val add: Boolean = false) {
    fun with(bright: Boolean = this.bright, add: Boolean = this.add) = OwnFile(file, glb, bright, add)
}
data class WeaponChoice(val colour: PartColour? = null, val own: OwnFile? = null, val sheath: Boolean = false)
/** a square in the big picture */
data class FaceBox(val x: Double = 176.0, val y: Double = 56.0, val s: Double = 160.0)
/** weak, normal or strong each */
data class Strength(val health: String = "normal", val attack: String = "normal", val defense: String = "normal")
data class Expert(val hp: Double? = null, val attack: Double? = null, val defense: Double? = null)
data class Draft(
    val key: String, val base: Int = CharCore.FIRST_BASES[0], val costume: Int = 1, val modId: String = "", val charId: String = "", val version: String = "1.0",
    val author: String = "", val name: String = "", val nameJa: String = "", val army: String = "",
    /** part -> colour, in the order they were touched */
    val colours: Map<String, PartColour> = emptyMap(), val model: OwnFile? = null, val weapon: WeaponChoice = WeaponChoice(),
    /** one of ALLIES, -1 = nobody comes along */
    val ally: Int = -1, val fx: FxChoice? = null, val moves: MoveSet? = null,
    val cg: Rgba? = null, val face: Rgba? = null, val kamon: Rgba? = null,
    /** the big picture is the page's photo of the model */
    val photo: Boolean = false, val faceBox: FaceBox = FaceBox(), val strength: Strength = Strength(), val expert: Expert? = null,
    val source: String = "", val mine: Boolean = false, val step: String = "base", val saved: Long = 0,
    /** got short ids after a package with long ones was made */
    val renamed: Boolean = false,
)
/** the general's level-1 values, from the player's own disc */
class BaseInfo(val base: Int, val hp: Double, val attack: Double, val defense: Double, val weapons: List<Int>)
/** draws a name: (text, w, h, vertical) */
typealias DrawText = (String, Int, Int, Boolean) -> Rgba
typealias DecodePicture = (ByteArray, String) -> Rgba

object CharCore {
    /** the first game version with extra characters */
    const val APP_MIN = "1.0.9"
    /** the generals a character can be made from: only what was looked at in a battle, with colours, own body and own weapon (the owner decides on more); the first is the one a new draft starts with */
    val FIRST_BASES = listOf(23, 2, 7, 19, 22, 28)
    /** the partners the game itself gives a general who chose none: those are known to work */
    val ALLIES = listOf(0, 1, 2, 3, 8, 10, 14, 16, 21, 22, 23, 24, 25)
    const val WEAPONS = 7
    /** from this share of the game's own points on, a "own" model is called mostly the game's shape */
    private const val GAME_SHAPE_FROM = 0.3
    /** is anything in the draft the maker brought themselves? A photo of the general that the page took is not */
    fun ownThings(d: Draft) = d.model != null || d.weapon.own != null || d.kamon != null || d.face != null || (d.cg != null && !d.photo)
    val STEPS_OF = mapOf("weak" to 0.85, "normal" to 1.0, "strong" to 1.15)

    private val MARKS = Regex("[\\u0300-\\u036f]"); private val NOT_ID = Regex("[^a-z0-9]+")
    /** a name as an id: latin letters and digits; "" when nothing is left (a Japanese name) */
    fun slug(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKD).replace(MARKS, "").lowercase().replace(NOT_ID, "_").trim('_').take(20).trimEnd('_')
    /** the words of a slug that fit into n letters; a first word that is longer is cut */
    private fun fit(s0: String, n: Int): String { var s = s0; while (s.length > n && '_' in s) s = s.substringBeforeLast('_'); return s.take(maxOf(1, n)) }
    private const val RANDOM = 36 * 36 * 36 * 36
    /**
     * Ids made once: they name the character's save record, so a later change of the name leaves them alone. Both are in the
     * name of every file the game loads for the character, so they stay short: IDS_LETTERS together.
     */
    fun giveIds(d: Draft, random: () -> Int = { kotlin.random.Random.nextInt(RANDOM) }): Draft {
        if (d.modId.isNotEmpty() && d.charId.isNotEmpty()) return d
        val s = slug(d.name).ifEmpty { "karakter" }
        val mod = d.modId.ifEmpty { fit(s, minOf(10, Sb3umod.IDS_LETTERS - 5 - (if (d.charId.isEmpty()) 6 else d.charId.length))).replace('_', '-') + "-" + (random() % RANDOM).toString(36).padStart(4, '0') }
        return d.copy(modId = mod, charId = d.charId.ifEmpty { fit(s, minOf(6, Sb3umod.IDS_LETTERS - mod.length)) })
    }
    /** other, short ids for a character from before they were kept short. For the game it is a new one: its level starts again */
    fun shortIds(d: Draft, random: () -> Int = { kotlin.random.Random.nextInt(RANDOM) }) = giveIds(d.copy(modId = "", charId = "", renamed = true), random)
    /** letters of the longest name the game gets for the draft's files (Sb3umod.longNames), told before they are made */
    fun nameLetters(d: Draft): Int {
        val files = arrayListOf("portrait.arc")
        if (d.model != null || d.colours.values.any { it.on }) files.add(modelPath(d))
        if (d.model != null) files.add(playerFile(d, "ev_face"))             // ev_hand has as many
        if (d.weapon.own != null || d.weapon.colour?.on == true) files.add(weaponPath(d, 0))
        if (CharFx.any(d.fx)) files.add(CharFx.effectFile(d.base))
        return "${Sb3umod.characterDir(d.modId, d.charId)}/".length + files.maxOf { it.length } - "nativeWii/".length - ".arc".length
    }

    // -------------------------------------------------------------------------------------------- what the disc says
    fun readBase(game: Game, base: Int): BaseInfo {
        val pl = Roster.BASES[base].pl; val at = "nativeWii/rom/jpn/result/$pl.arc"
        val m = Arc.parse(game.read(at) ?: throw IllegalArgumentException("File game tidak ditemukan: $at")).get("actorParam\\$pl\\$pl", Roster.PARAM_TYPE) ?: throw IllegalArgumentException("Data ${Roster.BASES[base].name} tidak ditemukan.")
        val r = Xfs.parse(m.data, strict = false).root!!; fun num(k: String) = (r[k] as? Number)?.toDouble() ?: 0.0
        val weapons = ArrayList<Int>()
        game.read("nativeWii/rom/game.arc")?.let { g -> val a = Arc.parse(g); for (k in 0 until 7) a.members.firstOrNull { it.name == "misc\\weapon_data\\wp000_0$k" }?.let { weapons.add(it.data.be16(0x0a)) } }
        return BaseInfo(base, num("mDefaultHp"), num("mAttackPower"), num("mDefensePower"), weapons)
    }
    /** the lowest and highest value of the 30 generals (Utage's level 1): outside of it only in the expert view */
    val USUAL = linkedMapOf("hp" to 19000.0..35000.0, "attack" to 130.0..400.0, "defense" to 50.0..260.0)
    /** the player's choice as numbers. Attack goes into the weapons, which counts in battle; health and defense go into `stats` */
    class Numbers(val stats: Map<String, Any?>?, val weaponAttack: List<Int>?)
    fun strengthOf(info: BaseInfo, d: Draft): Numbers {
        fun f(k: String) = STEPS_OF[k] ?: 1.0
        fun set(v: Double?) = v?.takeIf { it != 0.0 && !it.isNaN() }
        val e = d.expert ?: Expert(); val hp = JsMath.round(set(e.hp) ?: (info.hp * f(d.strength.health))); val defense = JsMath.round(e.defense ?: (info.defense * f(d.strength.defense)))
        val fa = set(e.attack)?.let { it / info.attack } ?: f(d.strength.attack)
        val weapons = if (info.weapons.size == 7 && fa != 1.0) info.weapons.map { maxOf(0, minOf(9999, JsMath.roundI((info.attack + it) * fa - info.attack))) } else null
        return Numbers(if (hp != info.hp || defense != info.defense) jo("hp" to hp, "attack" to info.attack, "defense" to defense) else null, weapons)
    }

    // -------------------------------------------------------------------------------------------- colours
    private val PART_NAMES = mapOf("body" to "body", "coat" to "coat", "hair" to "hair", "face" to "face", "cloth" to "coat", "cape" to "coat", "armor" to "body")
    /** the colour pictures of a model file by part: part -> member names */
    fun colourParts(arc: Arc, base: Int): LinkedHashMap<String, MutableList<String>> {
        val out = LinkedHashMap<String, MutableList<String>>(); val re = Regex("^${Roster.BASES[base].pl}_(.+?)(_2p)?_BM$", RegexOption.IGNORE_CASE)
        for (m in arc.members) {
            val hit = (if (m.type == ArcTypes.TEX) re.find(m.short) else null) ?: continue
            val word = hit.groupValues[1].lowercase().substringBefore('_').trimEnd { it in '0'..'9' }
            out.getOrPut(PART_NAMES[word] ?: word) { ArrayList() }.add(m.name)
        }
        return out
    }
    /** 255 = cloth, 0 = skin: skin is told by its colour in blocks of 8x8, so single brown threads don't count */
    fun clothMask(rgba: ByteArray, w: Int, h: Int, B: Int = 8): ByteArray {
        val bw = (w + B - 1) / B; val bh = (h + B - 1) / B; val votes = IntArray(bw * bh)
        for (y in 0 until h) for (x in 0 until w) {
            val o = (y * w + x) * 4; val (H, S, V) = Paint.rgb2hsv(rgba.u8(o), rgba.u8(o + 1), rgba.u8(o + 2))
            if (H >= 8 && H <= 33 && S >= 0.28 && S <= 0.75 && V >= 0.34) votes[y / B * bw + x / B]++
        }
        val skin = BooleanArray(bw * bh) { votes[it] > B * B * 0.55 }
        // a block with fewer than two skin neighbours is a patch of leather or metal, not a hand
        val keep = BooleanArray(skin.size)
        for (y in 0 until bh) for (x in 0 until bw) {
            if (!skin[y * bw + x]) continue
            var n = 0
            if (x + 1 < bw && skin[y * bw + x + 1]) n++; if (x > 0 && skin[y * bw + x - 1]) n++; if (y + 1 < bh && skin[(y + 1) * bw + x]) n++; if (y > 0 && skin[(y - 1) * bw + x]) n++
            keep[y * bw + x] = n >= 2
        }
        val mask = ByteArray(w * h) { -1 }
        for (y in 0 until h) for (x in 0 until w) {
            val X = x / B; val Y = y / B
            search@ for (j in -1..1) for (i in -1..1) if (Y + j in 0 until bh && X + i in 0 until bw && keep[(Y + j) * bw + X + i]) { mask[y * w + x] = 0; break@search }
        }
        return mask
    }
    /** a mask with soft edges (the mean of a square around each pixel) */
    private fun soften(mask: ByteArray, w: Int, h: Int, r: Int = 4): ByteArray {
        fun pass(src: ByteArray, n: Int, lines: Int, step: Int, line: Int): ByteArray {
            val out = ByteArray(src.size)
            for (l in 0 until lines) {
                var sum = 0; var cnt = 0
                for (i in 0 until minOf(r, n)) { sum += src.u8(l * line + i * step); cnt++ }
                for (i in 0 until n) {
                    if (i + r < n) { sum += src.u8(l * line + (i + r) * step); cnt++ }
                    if (i - r - 1 >= 0) { sum -= src.u8(l * line + (i - r - 1) * step); cnt-- }
                    out[l * line + i * step] = JsMath.roundI(sum.toDouble() / cnt).toByte()
                }
            }
            return out
        }
        return pass(pass(mask, w, h, 1, w), h, w, w, 1)
    }
    /** one picture in the chosen colour (the preview and the package use the same). Light raises the dark parts more than the bright ones, so nothing burns out */
    fun paintPart(rgba: ByteArray, w: Int, h: Int, c: PartColour): ByteArray {
        val src = rgba.copyOf(); val k = maxOf(0.1, c.v)
        for (i in src.indices step 4) {
            val v = maxOf(src.u8(i), src.u8(i + 1), src.u8(i + 2)) / 255.0; val f = if (k > 1) k / (1 + v * (k - 1)) else k
            for (q in 0 until 3) src[i + q] = minOf(255, JsMath.roundI(src.u8(i + q) * f)).toByte()
        }
        val cloth = Paint.recolour(src, null, RecolourParams(sat = c.sat, v = 1.0, colorize = true, colorHue = c.hue))
        if (!c.keepSkin) return cloth
        val mask = soften(clothMask(rgba, w, h), w, h); val out = rgba.copyOf()
        for (i in mask.indices) { val t = mask.u8(i) / 255.0; if (t != 0.0) for (q in 0 until 3) out[i * 4 + q] = JsMath.roundI(rgba.u8(i * 4 + q) * (1 - t) + cloth.u8(i * 4 + q) * t).toByte() }
        return out
    }
    private fun two(d: Draft) = if (d.costume != 0) "_2p" else ""
    private fun playerFile(d: Draft, s: String) = Roster.BASES[d.base].pl.let { "rom/player/$it/${it}_$s${two(d)}.arc" }
    private fun inner(d: Draft, s: String = "") = Roster.BASES[d.base].pl.let { "model\\game\\$it\\$it$s${two(d)}" }
    /** paths below nativeWii/ */
    fun modelPath(d: Draft) = playerFile(d, "model")
    fun weaponPath(d: Draft, k: Int) = playerFile(d, "wep0$k")
    fun modelMember(d: Draft) = inner(d)
    /** the weapon's colour pictures in one weapon file */
    fun weaponPictures(arc: Arc) = arc.members.filter { it.type == ArcTypes.TEX && CharModel.COLOUR_PICTURE.containsMatchIn(it.name) }
    private val BODY_BONE = Regex("^(body|arm)_j")
    /** the general's model and the first weapon's, to measure an own one against. weapon null: it can't be replaced (it is in the model file, or worn on the body and not held in a hand) */
    class Originals(val model: RmdModel, val weapon: RmdModel?)
    fun originals(game: Game, d: Draft): Originals {
        val model = Rmd.parse(Arc.parse(game.read("nativeWii/" + modelPath(d))!!).get(modelMember(d), ArcTypes.RMD)!!.data)
        val w = game.read("nativeWii/" + weaponPath(d, 0))?.let { Arc.parse(it).members.firstOrNull { m -> m.type == ArcTypes.RMD } }?.let { Rmd.parse(it.data) }
        return Originals(model, w?.takeIf { x -> x.bones.none { BODY_BONE.containsMatchIn(it.name) } })
    }
    /** the own model and weapon of a draft, read and looked at. A file that can't be read is a "stop" note */
    class Own(val model: OwnModel? = null, val weapon: OwnModel? = null, val notes: List<CharNote> = emptyList())
    fun readOwn(game: Game, d: Draft, decode: DecodePicture): Own {
        if (d.model == null && d.weapon.own == null) return Own()
        val orig = originals(game, d); val notes = ArrayList<CharNote>()
        fun one(k: String, x: OwnFile?, o: RmdModel?): OwnModel? {
            if (x == null) return null
            if (o == null) { notes.add(CharNote("stop", "NO_WEAPON", "Senjata karakter asal ini belum bisa diganti.", k)); return null }
            try {
                val own = CharModel.read(x.glb!!, decode); val l = CharModel.check(own, o, weapon = k == "weapon", add = k == "model" && x.add).toMutableList()
                if (l.none { it.level == "stop" } && CharModel.sharedWith(own, o) >= GAME_SHAPE_FROM) l.add(CharNote("warn", "GAME_SHAPE", "Bentuk ${if (k == "model") "modelnya" else "senjatanya"} masih banyak yang sama dengan aslinya di game. Pakai untuk dirimu sendiri, jangan dibagikan."))
                l.mapTo(notes) { CharNote(it.level, it.code, it.text, k) }
                return own
            } catch (e: RuntimeException) { notes.add(CharNote("stop", "UNREADABLE", e.message ?: "", k)); return null }
        }
        val model = one("model", d.model, orig.model); val weapon = one("weapon", d.weapon.own, orig.weapon)
        if (model != null && !d.model!!.add && notes.none { it.of == "model" && it.level == "stop" }) notes.add(CharNote("info", "FACE_STILL", "Di adegan cerita, wajah dan jari modelmu tidak bergerak.", "model"))
        return Own(model, weapon, notes)
    }
    private fun paint(m: Member, c: PartColour) { val p = Tex.rgba(m.data); m.setData(Tex.retexture(m.data, paintPart(p.rgba, p.w, p.h, c), p.w, p.h)) }
    /** one weapon file in the character's look: the colour, then the own weapon */
    fun dressWeapon(a: Arc, d: Draft, own: OwnModel?, tag: String = "own", resize: Resize = M3dMesh::resizeNearest): CharModel.PutWeapon? {
        val c = d.weapon.colour
        if (c != null && c.on && !(own != null && !d.weapon.sheath)) for (m in weaponPictures(a)) paint(m, c.copy(keepSkin = false))
        return if (own != null) CharModel.putWeapon(a, own, CharModel.Options(bright = d.weapon.own!!.bright, tag = tag, resize = resize), d.weapon.sheath) else null
    }
    /** the body as the character has it: an own model, the colours on what is still the general's. The preview and the package use the same */
    class Body(val arc: Arc, val put: CharModel.Put?, val changed: Boolean)
    fun dressBody(arc: Arc, d: Draft, own: OwnModel?, tag: String = "own", resize: Resize = M3dMesh::resizeNearest, log: (String) -> Unit = {}): Body {
        val put = if (own != null) CharModel.putModel(arc, modelMember(d), own, CharModel.Options(d.model!!.add, d.model.bright, tag, resize)) else null; var changed = put != null
        if (put == null || d.model!!.add || put.usesGame) for ((part, names) in colourParts(arc, d.base)) {
            val c = d.colours[part]?.takeIf { it.on } ?: continue
            for (n in names) { log(n.substringAfterLast('\\')); paint(arc.get(n, ArcTypes.TEX)!!, c); changed = true }
        }
        return Body(arc, put, changed)
    }
    /** the character's changed files: path below nativeWii/ of the general's file -> ARC */
    fun paintedFiles(game: Game, d: Draft, own: Own, tag: String, resize: Resize = M3dMesh::resizeNearest, log: (String) -> Unit = {}): LinkedHashMap<String, Arc> {
        val out = LinkedHashMap<String, Arc>(); fun open(rel: String) = game.read("nativeWii/$rel")?.let { Arc.parse(it) }
        val arc = open(modelPath(d)) ?: throw IllegalArgumentException("Model karakter asal tidak ditemukan.")
        val body = dressBody(arc, d, own.model, tag, resize, log); val put = body.put
        // unchanged: left out, the engine then takes the general's; the library refuses a file that changes nothing
        if (body.changed) out[modelPath(d)] = arc
        if (put != null) {
            log("model")
            // the close-up head and hands of the scenes
            for ((rel, parts) in listOf(playerFile(d, "ev_face") to listOf("head" to "_face"), playerFile(d, "ev_hand") to listOf("left" to "_handl", "right" to "_handr"))) {
                val a = open(rel) ?: continue; var n = 0
                for ((zone, s) in parts) if (a.get(inner(d, s), ArcTypes.RMD) != null) n += CharModel.putScene(a, inner(d, s), zone, put, CharModel.Options(add = d.model!!.add))
                if (n > 0 || !d.model!!.add) out[rel] = a
            }
        }
        if (own.weapon != null || d.weapon.colour?.on == true) for (k in 0 until WEAPONS) {
            val a = open(weaponPath(d, k)) ?: continue
            log("senjata ${k + 1}")
            dressWeapon(a, d, own.weapon, tag, resize)
            out[weaponPath(d, k)] = a
        }
        if (CharFx.any(d.fx)) {
            log("efek")
            val rel = CharFx.effectFile(d.base); val a = open(rel); val joints = Rmd.parseWrapper(arc.get(modelMember(d), ArcTypes.RMD)!!.data).records.mapTo(HashSet()) { it.joint.toLong() }
            if (a != null && CharFx.dress(game, d.base, a, d.fx) { it in joints }.isNotEmpty()) out[rel] = a
        }
        // a file in which nothing came out different (a weapon without a colour picture): left out as well, for the same reason
        out.entries.removeAll { (p, a) -> val o = Arc.parse(game.read("nativeWii/$p")!!); o.members.size == a.members.size && a.members.indices.all { a.members[it].key == o.members[it].key && a.members[it].data.contentEquals(o.members[it].data) } }
        return out
    }

    // -------------------------------------------------------------------------------------------- pictures
    /** the square `box` of a picture, scaled to n x n (averaged) */
    fun cropTo(img: Rgba, box: FaceBox, n: Int): Rgba {
        val out = Roster.blank(n, n); val k = box.s / n; val sub = maxOf(1, minOf(8, Math.ceil(k).toInt()))
        for (j in 0 until n) for (i in 0 until n) {
            var r = 0; var g = 0; var b = 0; var a = 0
            for (v in 0 until sub) for (u in 0 until sub) {
                val X = Math.floor(box.x + (i + (u + 0.5) / sub) * k).toInt(); val Y = Math.floor(box.y + (j + (v + 0.5) / sub) * k).toInt()
                if (X < 0 || Y < 0 || X >= img.w || Y >= img.h) continue
                val o = (Y * img.w + X) * 4; val A = img.rgba.u8(o + 3)
                r += img.rgba.u8(o) * A; g += img.rgba.u8(o + 1) * A; b += img.rgba.u8(o + 2) * A; a += A
            }
            if (a == 0) continue
            val o = (j * n + i) * 4; fun put(c: Int, v: Double) { out.rgba[o + c] = JsMath.roundI(v).toByte() }
            put(0, r.toDouble() / a); put(1, g.toDouble() / a); put(2, b.toDouble() / a); put(3, a.toDouble() / (sub * sub))
        }
        return out
    }
    /** a plain backdrop for the small face: the select page's faces have no holes */
    private fun backdrop(n: Int, hue: Double): Rgba {
        val img = Roster.blank(n, n); val f = hue % 360 / 360
        for (y in 0 until n) {
            val v = 120 - 70 * (y.toDouble() / n); val c = IntArray(3) { JsMath.roundI(v * (0.4 + 0.6 * (0.5 + 0.5 * Math.cos(2 * Math.PI * (f - it / 3.0))))) }
            for (x in 0 until n) { val o = (y * n + x) * 4; for (q in 0 until 3) img.rgba[o + q] = c[q].toByte(); img.rgba[o + 3] = -1 }
        }
        return img
    }
    fun mainHue(d: Draft) = d.colours.values.firstOrNull { it.on }?.hue ?: 210.0
    /** every picture the game shows for the character, from the player's few: the big picture, a crest and the names */
    fun makePictures(d: Draft, text: DrawText): LinkedHashMap<String, Rgba?> {
        val cg = d.cg ?: return linkedMapOf("cg" to null, "name" to null, "face" to d.face)
        val n = d.name.trim(); val box = d.faceBox; val wide = FaceBox(box.x - box.s * 0.25, box.y - box.s * 0.1, box.s * 1.5)
        fun place(w: Int, h: Int, img: Rgba, x: Int, y: Int) = Roster.blit(Roster.blank(w, h), img, 0, 0, img.w, img.h, x, y)
        val face = d.face ?: backdrop(72, mainHue(d)).let { f -> Roster.blit(f, cropTo(cg, box, 72), 0, 0, 72, 72, 0, 0); Rgba(Roster.diamondMask(f.rgba), 72, 72) }
        val art = linkedMapOf<String, Rgba?>("cg" to cg, "face" to face,
            "name" to place(512, 64, text(n, 304, 52, false), 104, 6),
            "name128" to place(128, 64, text(n, 124, 28, false), 2, 18),
            "cp_name_pl" to place(128, 64, text(n, 124, 22, false), 2, 1),      // the screens draw the upper row (rows 0 to about 24)
            "cp_face_msg" to place(128, 64, cropTo(cg, wide, 64), 32, 0),
            "cp_face" to cropTo(cg, wide, 128),
            "evp" to place(128, 256, text(n, 60, 248, true), 2, 4))              // the duel's opening: the name in the left half
        if (d.army.isNotBlank()) art["army"] = place(128, 32, text(d.army.trim(), 122, 26, false), 3, 3)
        if (d.kamon != null) art["kamon"] = d.kamon
        return art
    }

    // -------------------------------------------------------------------------------------------- checks in plain words
    private fun points(s: String) = s.codePointCount(0, s.length)
    /** what is missing or odd in the draft. own: readOwn()'s notes */
    fun checkDraft(d: Draft, info: BaseInfo? = null, own: List<CharNote> = emptyList()): List<CharNote> {
        val out = ArrayList<CharNote>(); val len = points(d.name.trim()); val general = Roster.BASES[d.base].name
        fun note(level: String, code: String, text: String) { out.add(CharNote(level, code, text)) }
        if (len == 0) note("stop", "NAME", "Nama karakter belum diisi.")
        if (len > 40) note("stop", "NAME_LONG", "Nama terlalu panjang. Paling banyak 40 huruf.")
        else if (len > 18) note("warn", "NAME_SMALL", "Nama ini panjang, jadi hurufnya akan kecil di dalam game.")
        if (d.author.isBlank()) note("stop", "AUTHOR", "Nama pembuat belum diisi.")
        if ((d.modId.isNotEmpty() && !Sb3umod.ID_RE.matches(d.modId)) || (d.charId.isNotEmpty() && !Sb3umod.CHAR_ID_RE.matches(d.charId))) note("stop", "ID", "Kode karakter tidak bisa dipakai. Pakai huruf kecil dan angka.")
        else if (d.modId.isNotEmpty() && d.charId.isNotEmpty() && nameLetters(d) > Sb3umod.NAME_LETTERS) note("stop", "ID_LONG", "Kode karakter ini, yang dibuat dari namanya, terlalu panjang. Game bisa macet di loading. Tekan Pendekkan kode. Namanya tetap, tapi levelnya di game mulai dari awal.")
        if (d.renamed) note("warn", "ID_NEW", "Kode karakter ini sudah dipendekkan. Hapus versi lamanya dari aplikasi sebelum memasang yang baru.")
        if (d.cg == null) note("stop", "PICTURE", "Gambar besar belum ada.")
        else if (d.cg.w != 512 || d.cg.h != 512) note("stop", "PICTURE_SIZE", "Gambar besar harus 512 x 512.")
        if (ownThings(d) && d.source.isBlank()) note("stop", "SOURCE", "Tulis dulu dari mana gambar dan modelnya.")
        if (ownThings(d) && !d.mine) note("stop", "MINE", "Pastikan dulu gambar dan modelnya boleh kamu pakai.")
        if (d.army.isBlank()) note("info", "ARMY", "Nama pasukan kosong. Game menampilkan pasukan karakter asalnya.")
        if (d.kamon == null) note("info", "CREST", "Lambang kosong. Game menampilkan lambang karakter asalnya.")
        out.addAll(own)
        if (CharFx.any(d.fx)) note("info", "FX_SHARED", "Percikan dan debu yang dipakai semua karakter warnanya tetap.")
        if (d.model == null && d.colours.values.none { it.on }) note("warn", "SAME_LOOK", "Warna belum diubah. Di pertempuran karakter ini tampak sama dengan $general.")
        if (info != null) {
            if (strengthOf(info, d).stats != null) note("warn", "STATS_SHOWN_ONLY", "Kesehatan dan pertahanan baru tampil di layar pilih. Di pertempuran nilainya masih milik karakter asalnya. Serangan sudah berlaku.")
            val e = d.expert ?: Expert(); val v = mapOf("hp" to (e.hp ?: 0.0), "attack" to (e.attack ?: 0.0), "defense" to (e.defense ?: 0.0)); val hp = v.getValue("hp"); val defense = v.getValue("defense")
            if ((hp != 0.0 && (hp < 1000 || hp > 99999)) || v.getValue("attack") > 2000 || defense < 0 || defense > 2000) note("stop", "STATS_RANGE", "Angka kekuatan di luar batas game.")
            else if (USUAL.any { (k, r) -> v.getValue(k) != 0.0 && v.getValue(k) !in r }) note("warn", "STATS_UNUSUAL", "Ada angka yang di luar kebiasaan karakter asli. Permainan bisa terlalu mudah atau terlalu sulit.")
        }
        val m = d.moves; val g = Moves.GENS[d.base]
        if (m != null && g != null && !Moves.samePlain(m, d.base)) {
            fun name(k: String) = Moves.BUTTONS.getValue(k).name
            val late = Moves.SKILLS.filter { g.lv.getValue(it)[0] > 1 }
            if (late.isNotEmpty()) note("info", "MOVES_LEVEL", "Tombol jurus terbuka seperti di karakter asalnya: ${late.joinToString(", ") { "${name(it)} di level ${g.lv.getValue(it)[0]}" }}.")
            val cut = Moves.goesOn(d.base).filter { k -> m.finish == k || Moves.SKILLS.any { b -> m.skills[b].let { it != null && it.size > 1 && k in it } } }
            if (cut.isNotEmpty()) note("info", "MOVES_CUT", "Jurus ${cut.joinToString(", ") { name(it) }} biasanya punya lanjutan. Lanjutannya hanya keluar kalau jurus itu sendirian di satu tombol.")
            for (k in g.stay) note("info", "MOVES_STAY", "Jurus ${name(k)} karakter ini ditahan dulu, baru dilepas. Jadi jurus itu hanya bisa sendirian di tombolnya sendiri.")
            note("info", "MOVES_LIST", "Daftar jurus di menu jeda masih menampilkan susunan karakter asalnya.")
        }
        note("info", "SAME_COSTUME", "Kalau pemain 2 memakai $general dengan kostum ${d.costume + 1}, ${if (d.model != null) "tampilan" else "warna"} keduanya bisa tertukar.")
        if (d.weapon.own != null || d.weapon.colour?.on == true) note("info", "SAME_WEAPON", "Kalau $general yang asli ada di pertempuran yang sama, senjata keduanya bisa tertukar.")
        return out
    }
    @Suppress("UNCHECKED_CAST") private fun files(man: Map<String, Any?>) = man["files"] as List<Map<String, Any?>>
    @Suppress("UNCHECKED_CAST") private fun ops(f: Map<String, Any?>) = f["members"] as? List<Map<String, Any?>> ?: emptyList()
    /** names of whole members of the game inside the package: none may be there */
    fun ownWork(game: Game, manifest: Map<String, Any?>, payloads: Map<String, ByteArray>): List<String> {
        val bad = ArrayList<String>(); val disc = HashMap<String, List<Member>>()
        for (f in files(manifest)) {
            val path = f["path"] as String; val from = f["from"] as? String ?: if (game.read(path) != null) path else continue
            for (o in ops(f)) {
                if (o["payload"] == null || o["op"] == "patch") continue
                val p = payloads[o["payload"] as String]!!
                if (disc.getOrPut(from) { Arc.parse(game.read(from)!!).members }.any { it.size == p.size && it.data.contentEquals(p) }) bad.add(o["member"] as String)
            }
        }
        return bad
    }
    /** a picture of the player's own model or weapon in a file of the general: <model>_<six digits of the character's tag><number>_BM */
    private val OWN_PICTURE = Regex("_[0-9a-f]{6}\\d+_BM$")
    /** what the game moves, shows and hides a model by: its bones and parts */
    private fun skeleton(rmd: ByteArray): List<Any?> { val m = Rmd.parse(rmd); return listOf(m.wrapper.records.map { listOf(it.joint, it.parent, it.node) }, m.bones.map { listOf(it.name, it.parent, it.bind.toList()) }) }
    class Built(val pkg: Sb3umod.Package, val files: Map<String, ByteArray>, val changed: List<String>)
    /** the finished package, put on the player's disc once: throws when it can't be installed */
    fun checkBuilt(game: Game, bytes: ByteArray): Built {
        val pkg = Sb3umod.readPackage(bytes); val art = Roster.checkArt(pkg.manifest, pkg.files)
        if (art.isNotEmpty()) throw IllegalArgumentException(art.joinToString("; "))
        val res = Sb3umod.applyPackages(game, listOf(pkg))
        if (res.refused.isNotEmpty()) throw IllegalArgumentException(res.refused[0].second)
        val bad = ownWork(game, pkg.manifest, pkg.files)
        if (bad.isNotEmpty()) throw IllegalArgumentException("Paket berisi data asli game: ${bad.joinToString(", ")}")
        // colours that were really changed, read back from the merged files
        val changed = ArrayList<String>(); val c = (pkg.manifest["characters"] as List<*>)[0] as Map<*, *>; val base = (c["base"] as Number).toInt(); val dir = "nativeWii/roster/${pkg.id}/${c["id"]}/"
        for ((path, data) in res.files) {
            if (path == dir + "moveset.toml") { val t = Moves.parse(String(data, Charsets.UTF_8), base) ?: throw IllegalArgumentException("moveset.toml: isinya tidak dikenal"); if (!Moves.samePlain(t.moves, base)) changed.add("moveset.toml"); continue }
            if (!path.startsWith(dir + "rom/")) continue
            val now = Arc.parse(data); val was = Arc.parse(game.read("nativeWii/" + path.substring(dir.length))!!)
            if (was.members.any { now.get(it.name, it.type) == null }) throw IllegalArgumentException("$path: ada isi yang hilang")
            val copied = files(pkg.manifest).firstOrNull { it["path"] == path }?.let { f -> ops(f).filter { it.containsKey("copy") }.mapTo(HashSet()) { "${it["member"]}:${it["type"]}" } } ?: emptySet<String>()
            for (m in now.members) {
                val o = was.get(m.name, m.type); val said = "${m.name} ${ArcTypes.NAMES[m.type] ?: ""}".trim()
                if (o == null && (m.key in copied || (m.type == ArcTypes.TEX && OWN_PICTURE.containsMatchIn(m.name)))) { changed.add(said); continue }      // from the player's own disc, or the maker's own picture
                if (o == null) throw IllegalArgumentException("${m.name}: tidak ada di file aslinya")
                if (o.size == m.size && o.data.contentEquals(m.data)) continue
                if (m.type == ArcTypes.RMD && skeleton(m.data) != skeleton(o.data)) throw IllegalArgumentException("${m.name}: rangkanya berubah")
                if (m.type == ArcTypes.EFL && !CharFx.onlyColours(m.data, o.data)) throw IllegalArgumentException("${m.name}: selain warnanya ada yang berubah")
                if (m.type == ArcTypes.TEX) { val a = Tex.parse(m.data); val b = Tex.parse(o.data); if (a.width != b.width || a.height != b.height || a.fmt != b.fmt || a.mips != b.mips) throw IllegalArgumentException("${m.name}: bentuk gambar berubah") }
                changed.add(said)
            }
        }
        return Built(pkg, res.files, changed)
    }

    // -------------------------------------------------------------------------------------------- the package
    /** a draft that lacks something: `notes` with a "stop" */
    class NotReady(val notes: List<CharNote>) : IllegalArgumentException(notes.filter { it.level == "stop" }.joinToString(" ") { it.text })
    class Result(val bytes: ByteArray, val manifest: Map<String, Any?>, val draft: Draft, val info: BaseInfo, val notes: List<CharNote>, val changed: List<String>, val files: Map<String, ByteArray>)
    /** draft -> its package. `text` draws names, `decode` reads the pictures of an own model. Throws a plain sentence when the draft has a "stop" */
    fun build(game: Game, d0: Draft, text: DrawText, decode: DecodePicture, resize: Resize = M3dMesh::resizeNearest, zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
              random: () -> Int = { kotlin.random.Random.nextInt(RANDOM) }, log: (String) -> Unit = {}): Result {
        val info = readBase(game, d0.base); val own = readOwn(game, d0, decode); val notes = checkDraft(d0, info, own.notes)
        if (notes.any { it.level == "stop" }) throw NotReady(notes)
        val d = giveIds(d0, random); val s = strengthOf(info, d); val dir = Sb3umod.characterDir(d.modId, d.charId) + "/"; val tag = Sb3umod.uiTag(d.modId, d.charId)
        val painted = paintedFiles(game, d, own, tag.take(6), resize, log)
        val edits = painted.entries.associateTo(LinkedHashMap()) { dir + it.key to it.value }; val sources = painted.keys.associate { dir + it to "nativeWii/$it" }
        val newFiles = LinkedHashMap<String, ByteArray>()
        for ((n, b) in Roster.selectArcs(tag, makePictures(d, text))) newFiles[dir + n] = b
        // the partner and the mixed skills; a file with only the partner in it changes nothing else
        Moves.write(d.base, d.moves, if (d.ally in ALLIES && d.ally != d.base) d.ally else -1)?.let { newFiles[dir + "moveset.toml"] = it.toByteArray(Charsets.UTF_8) }
        // players with the Japanese game get the Japanese name in the pictures too
        val name = d.name.trim(); val ja = d.nameJa.trim(); val langs = LinkedHashMap<String, Map<String, ByteArray>>()
        if (ja.isNotEmpty() && ja != name && dir + "portrait.arc" in newFiles) langs[dir + "portrait.arc"] = mapOf("ja" to Roster.selectArcs(tag, makePictures(d.copy(name = ja), text)).getValue("portrait.arc"))
        val names = jo("en" to name, "id" to name); if (ja.isNotEmpty()) names["ja"] = ja
        val ch = jo("id" to d.charId, "base" to d.base, "costume" to d.costume, "names" to names, "voice" to "base", "unlock" to "always", "group" to "mod")
        s.stats?.let { ch["stats"] = it }; ch["own_names"] = true; s.weaponAttack?.let { ch["weapon_attack"] = it }
        val meta = jo("id" to d.modId, "name" to name, "version" to d.version, "author" to d.author.trim(),
            "description" to listOf("Dibuat dengan Utage Mod Studio dari ${Roster.BASES[d.base].name}.", d.source.trim()).filter { it.isNotEmpty() }.joinToString("\n"),
            "bases" to jo("any" to true, "tested" to emptyList<String>()), "app_min" to APP_MIN)
        val pkg = Sb3umod.buildPackage(meta, edits, game, copies = false, zone = zone, sources = sources, newFiles = newFiles, characters = listOf(ch), langs = langs)
        Sb3umod.longNames(pkg.manifest).firstOrNull()?.let { throw IllegalArgumentException("Kode karakter terlalu panjang: ${it.path.substringAfterLast('/')} (${it.letters} huruf, paling banyak ${Sb3umod.NAME_LETTERS}).") }
        val built = checkBuilt(game, pkg.bytes)
        return Result(pkg.bytes, pkg.manifest, d, info, notes, built.changed, built.files)
    }
}
