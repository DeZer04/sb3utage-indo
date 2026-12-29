package io.github.dezer04.sb3umodstudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** "Buat Karakter" against the web's own results (golden/maker_golden.mjs says what the suites hold) */
class MakerTest {
    companion object {
        val game by lazy { FolderGame(Golden.root!!, true) }
        /** made by the golden script; on a PC without game files the suites that need them are left out */
        val glbDir = File(System.getProperty("sb3u.makerglb") ?: "build/glb-karakter")
        fun glb(n: String): ByteArray = File(glbDir, n).takeIf { it.exists() }?.readBytes() ?: "bukan glb".toByteArray()
        /** a drawn name: every letter its own pattern of dots */
        val text: DrawText = { s, w, h, vertical ->
            val c = s.codePoints().toArray(); val n = c.size; val rgba = ByteArray(w * h * 4)
            for (y in 0 until h) for (x in 0 until w) {
                val k = c[(if (vertical) y else x) * n / (if (vertical) h else w)]; val on = (x * 7 + y * 13 + k * 31) % 5 < 3; val o = (y * w + x) * 4
                rgba[o] = -1; rgba[o + 1] = k.toByte(); rgba[o + 2] = (x * y).toByte(); rgba[o + 3] = (if (on) 255 else k % 3 * 80).toByte()
            }
            Rgba(rgba, w, h)
        }
        private fun paint(w: Int, h: Int, at: (Int, Int) -> IntArray?) = Rgba(ByteArray(w * h * 4).also { d -> for (y in 0 until h) for (x in 0 until w) at(x, y)?.forEachIndexed { q, v -> d[(y * w + x) * 4 + q] = v.toByte() } }, w, h)
        fun picture(k: String): Rgba = when (k) {
            "cg" -> paint(512, 512) { x, y -> val q = (x - 256) * (x - 256) + (y - 240) * (y - 240); if (q < 200 * 200) intArrayOf(x, y, x + y, if (q < 190 * 190) 255 else 100) else null }
            "face" -> paint(72, 72) { x, y -> intArrayOf(3 * x, 3 * y, 90, if (Math.abs(x - 36) + Math.abs(y - 36) < 34) 255 else 0) }
            else -> paint(256, 256) { x, y -> if ((x xor y) and 32 != 0) intArrayOf(255, 255, 255, (x + y) shr 1) else null }
        }
        val decode: DecodePicture = { b, _ -> Gltf.decodePng(b).let { Rgba(it.rgba, it.w, it.h) } }
        @Suppress("UNCHECKED_CAST")
        fun draft(json: String): Draft {
            val m = LinkedHashMap(Json.parse(json) as Map<String, Any?>); m.putIfAbsent("base", 23.0); m.putIfAbsent("costume", 1.0)
            val art = m["art"] as? List<*> ?: emptyList<Any?>(); fun file(o: Any?) = ((o as? Map<*, *>)?.get("file") as? String)?.let(::glb)
            return DraftStore.fromJson("uji", m, { k -> if (k in art) picture(k) else null }) { k -> file(if (k == "model") m["model"] else (m["weapon"] as? Map<*, *>)?.get("own")) }
        }
        fun notes(l: List<CharNote>) = l.map { listOf(it.level, it.code, it.text, it.of) }
        private val STRONG = Strength("strong", "strong", "weak"); private val WEAK = Strength("weak", "weak", "strong")
        private fun on(hue: Double, sat: Double = 1.0, v: Double = 1.0, skin: Boolean = true) = PartColour(true, hue, sat, v, skin)
    }
    private val full = Draft("uji", name = "Kaze Rin", author = "Uji Coba", army = "Kaze", source = "gambar sendiri", mine = true)

    private fun whole(id: String): Any? {
        val r = try { CharCore.build(game, draft(id), text, decode, random = { 1234567 }) } catch (e: IllegalArgumentException) { return jo("throws" to e.message) }
        val v = VerifyRun.run(r.bytes, game); val m = r.manifest
        return jo("bytes" to listOf(r.bytes.size, Golden.sha(r.bytes)), "characters" to m["characters"], "format" to m["format_version"], "manifest" to sha256Hex(Json.stringify(m)), "notes" to notes(r.notes), "changed" to r.changed,
            "files" to r.files.map { (p, d) -> listOf(p, d.size, Golden.sha(d)) }, "verdict" to v.verdict, "answer" to v.answer.let { listOf(it.level, it.text) }, "findings" to v.findings.map { listOf(it.level, it.code, it.where, it.text) })
    }
    private fun halves(suite: String, part: Int, of: Int, compute: (String) -> Any?) { var i = 0; Golden.check(suite, filter = { i++ % of == part }, compute = compute) }
    @Test fun packages0() = halves("makerpkg", 0, 2, ::whole)
    @Test fun packages1() = halves("makerpkg", 1, 2, ::whole)
    @Test fun ownModels() {
        val dll = File(System.getProperty("sb3u.meshdll") ?: "-"); assumeTrue("the simplifier's PC build is missing: $dll", dll.exists())
        Simplifier.loader = { System.load(dll.absolutePath) }
        assumeTrue("no own models: run golden/make_golden.mjs makerown", File(glbDir, "doll.glb").exists())
        Golden.check("makerown", compute = ::whole)
    }

    private fun small(img: Rgba) = listOf(img.w, img.h, Golden.sha(img.rgba))
    @Test fun pieces() = Golden.check("maker", filter = { !it.id.startsWith("own|") && it.id != "zones" }) { id ->
        val a = id.split('|', limit = 2); val b = a.getOrElse(1) { "" }
        when (a[0]) {
            "slug" -> listOf("Kaze Rin", "Ōtani  no. 2!", "風", "a".repeat(50), "", "Ébène--Noir_7", "Sasuke Uchiha dari Desa Konoha").map(CharCore::slug)
            "ids" -> listOf("Kaze Rin", "風", "Ōtani  no. 2!", "Naruto", "Sasuke Uchiha dari Desa", "x", "ab cd ef gh ij kl").map { n -> val d = CharCore.giveIds(Draft("a", name = n)) { 1234567 }; val e = CharCore.shortIds(d.copy(name = "Baru")) { 5 }; listOf(d.modId, d.charId, CharCore.nameLetters(d), e.modId, e.charId, e.renamed) }
            "base" -> {
                val n = b.toInt(); val info = CharCore.readBase(game, n); fun q(d: Draft) = CharCore.strengthOf(info, d).let { listOf(it.stats, it.weaponAttack) }
                listOf(info.hp, info.attack, info.defense, info.weapons, listOf(STRONG, WEAK).map { q(Draft("a", n, strength = it)) }, q(Draft("a", n, expert = Expert(31000.0, 333.0, 0.0))))
            }
            "colour" -> {
                val (n, costume) = b.split('|').map { it.toInt() }; val d = Draft("a", n, costume); val arc = Arc.parse(game.read("nativeWii/" + CharCore.modelPath(d))!!); val parts = CharCore.colourParts(arc, n)
                val p = Tex.rgba(arc.get(parts.values.first()[0], ArcTypes.TEX)!!.data)
                jo("parts" to parts.map { (k, v) -> listOf(k, v) }, "mask" to Golden.sha(CharCore.clothMask(p.rgba, p.w, p.h)),
                    "painted" to listOf(on(190.0, 1.1, 2.6), on(350.0, 0.4, 0.5), on(40.0, 2.0, 1.0, false), on(0.0, 0.0)).map { Golden.sha(CharCore.paintPart(p.rgba, p.w, p.h, it)) },
                    "weapon" to game.read("nativeWii/" + CharCore.weaponPath(d, 0))?.let { w -> CharCore.weaponPictures(Arc.parse(w)).map { it.name } })
            }
            "pictures" -> CharCore.makePictures(draft(b), text).entries.filter { it.value != null }.map { (k, v) -> listOf(k) + small(v!!) }
            "select" -> Roster.selectArcs("0123456789abcdef", CharCore.makePictures(full.copy(cg = picture("cg"), kamon = picture("kamon")), text)).map { (n, d) -> listOf(n, d.size, Golden.sha(d)) }
            "previews" -> { val p = CharCore.makePictures(full.copy(cg = picture("cg")), text); val atlas = Roster.picture(game.read(Roster.ATLAS_PATH)!!, Roster.ATLAS_MEMBER)
                listOf(Roster.portraitPreview(p["cg"], p["name"]), Roster.gridPreview(p["face"], atlas, 3), Roster.gridPreview(p["face"])).map(::small) }
            "notes" -> draft(b).let { notes(CharCore.checkDraft(it, CharCore.readBase(game, it.base))) }
            "moves" -> {
                val n = b.toInt(); val p = Moves.plain(n); val K = Moves.SKILLS
                val mixes = listOf(p, p.copy(skills = p.skills + mapOf(K[0] to listOf(K[1]), K[1] to listOf(K[0]))), MoveSet(p.skills + mapOf(K[0] to listOf(K[0], K[2]), K[3] to listOf(K[2], K[1], K[0])), 2, K[1]), MoveSet(emptyMap(), 9, "x"))
                listOf(Moves.canMix(n), Moves.canCombo(n), Moves.goesOn(n), K.map { Moves.offers(n, it) }) + mixes.mapIndexed { i, m ->
                    val r = Moves.read(m, n); val t = Moves.write(n, m, if (i % 2 == 1) 8 else -1); val q = t?.let { Moves.parse(it, n) }
                    listOf(moves(r), Moves.samePlain(m, n), t?.let { sha256Hex(it) }, q?.let { listOf(moves(it.moves), it.ally) }, Moves.parse((t ?: "") + "\n", n) == null)
                }
            }
            "effects" -> { val e = CharFx.effectsOf(game, b.toInt()); listOf(e.list.map { x -> listOf(x.slot, x.path, x.group, CharFx.GROUPS.map { x.uses[it] }, x.trail) }, CharFx.GROUPS.map { e.calls[it] }) }
            else -> throw IllegalArgumentException(id)
        }
    }
    private fun moves(m: MoveSet) = jo("skills" to m.skills, "chain" to m.chain, "finish" to m.finish)
    @Test fun ownFiles() { assumeTrue(File(glbDir, "doll.glb").exists()); Golden.check("maker", filter = { it.id.startsWith("own|") || it.id == "zones" }) { id ->
        if (id != "zones") return@check notes(CharCore.readOwn(game, draft(id.substring(4)), decode).notes)
        val o = CharCore.originals(game, Draft("a")); val own = CharModel.read(glb("doll.glb"), decode)
        listOf(CharModel.zoneNodes(o.model).map { (k, v) -> listOf(k, v) }, CharModel.sharedWith(own, o.model), own.unit, own.prims.size)
    } }

    /** a draft that is put away comes back whole, and a folder with something broken in it doesn't stop the list */
    @Test fun draftsAreKept() {
        val dir = java.nio.file.Files.createTempDirectory("konsep").toFile()
        try {
            val s = DraftStore(dir); val key = s.newKey()
            val d = full.copy(key = key, base = 22, costume = 0, nameJa = "風", colours = linkedMapOf("hair" to on(12.5), "body" to on(200.0, 1.2, 0.8, false)), model = OwnFile("topi.glb", byteArrayOf(1, 2, 3), bright = true, add = true),
                weapon = WeaponChoice(on(5.0), OwnFile("palu.glb", byteArrayOf(4), false), true), ally = 8, fx = FxChoice(FxTone(true, 20.0), mapOf("skill" to FxTone(false, 7.0, 0.5, 1.5, false)), mapOf("ougi" to 3)),
                moves = Moves.plain(22).let { it.copy(skills = it.skills + (Moves.SKILLS[0] to listOf(Moves.SKILLS[1]))) }, cg = picture("cg"), kamon = picture("kamon"), photo = true, faceBox = FaceBox(1.5, 2.0, 99.0), strength = STRONG, expert = Expert(hp = 25000.0),
                step = "moves", saved = 1_798_000_000_123, renamed = true, modId = "kaze-rin-qglj", charId = "kaze")
            s.save(d); s.save(d)
            for (store in listOf(s, DraftStore(dir))) {
                val e = store.load(key)!!
                assertEquals(DraftStore.toJson(d).let { Json.stringify(it) }, DraftStore.toJson(e).let { Json.stringify(it) })
                assertEquals(listOf(d.cg!!.rgba, d.kamon!!.rgba, d.model!!.glb!!, d.weapon.own!!.glb!!).map(Golden::sha), listOf(e.cg!!.rgba, e.kamon!!.rgba, e.model!!.glb!!, e.weapon.own!!.glb!!).map(Golden::sha)); assertNull(e.face)
            }
            // what was taken out is gone from the disk too; an own file that is lost leaves its name
            s.save(d.copy(kamon = null, model = null)); assertEquals(listOf("cg.png", "draft.json", "weapon.glb"), File(dir, key).list()!!.sorted())
            File(File(dir, key), "weapon.glb").delete(); assertEquals("palu.glb" to null, DraftStore(dir).load(key)!!.weapon.own!!.let { it.file to it.glb })
            File(dir, "rusak").mkdirs(); File(dir, "rusak/draft.json").writeText("{"); File(dir, "baru").mkdirs(); File(dir, "baru/draft.json").writeText("{\"v\":2,\"base\":1}"); File(dir, "bukan-ini.txt").writeText("x")
            assertEquals(listOf(key to false, "baru" to true, "rusak" to true), s.list().sortedBy { it.broken }.let { l -> l.take(1) + l.drop(1).sortedBy { it.key } }.map { it.key to it.broken })
            assertNull(s.load("rusak")); assertNull(s.load("tidakada")); assertThrows(IllegalArgumentException::class.java) { s.delete("../x") }
            s.delete(key); assertEquals(2, s.list().size)
        } finally { dir.deleteRecursively() }
    }

    /** a character has its own page: the Mod page would leave out what it doesn't know, so it doesn't open one */
    @Test fun modPageLeavesCharactersAlone() {
        val r = CharCore.build(game, full.copy(cg = picture("cg")), text, decode, random = { 1234567 })
        val e = assertThrows(IllegalArgumentException::class.java) { io.github.dezer04.sb3umodstudio.core.studio.ModPackage.open(io.github.dezer04.sb3umodstudio.core.studio.Studio(game), r.bytes) }
        assertTrue(e.message!!, "format_version 2 lebih baru dari studio ini" in e.message!!)
    }
}
