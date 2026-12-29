package io.github.dezer04.sb3umodstudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The mod check against the web's (golden "verify"): the game's own files, members broken on purpose, whole packages. */
class VerifyTest {
    private val D = "nativeWii/rom/player/pl008/"
    private val B = "nativeWii/rom/battle.arc"
    private val EV = "nativeWii/rom/demo/evm/evm001_00.arc"
    private val shared by lazy { Arc.parse(Golden.read(B)).members.mapTo(HashSet()) { it.name } }

    /** golden/make_golden.mjs fuzz() */
    private fun fuzz(src: ByteArray, seed: Int): ByteArray {
        var d = src.copyOf(); var x = (seed * 2654435761L).toInt()
        fun next(): Long { x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5); return x.toLong() and 0xFFFFFFFFL }
        val n = 1 + (next() % 3).toInt(); val VAL = longArrayOf(0, 0xFFFFFFFFL, 0x7FFFFFFF, 0x7FC00000, 1, 0x100, d.size.toLong(), d.size - 4L)
        val wide = if (seed % 2 != 0) d.size else minOf(d.size, 0x400)
        for (i in 0 until n) {
            val kind = (next() % 5).toInt(); val at = (next() % wide).toInt()
            if (kind == 0) { val v = (next() and 255).toByte(); if (at < d.size) d[at] = v }
            else if (kind == 1 || kind == 2) { val o = at and 3.inv(); if (o + 4 <= d.size) d.put32(o, VAL[(next() % 8).toInt()]) }
            else if (kind == 3) { val o = at and 1.inv(); if (o + 2 <= d.size) d.put16(o, (next() and 0xFFFF).toInt()) }
            else if (i == 0 && seed % 4 == 0) d = d.copyOf(minOf(d.size, 16 + (next() % d.size).toInt()))
            else { val o = at and 3.inv(); if (o + 4 <= d.size) d.put32(o, next() % 64) }
        }
        var i = 0
        while (i + 40 <= minOf(d.size, 0x100)) { if (d.be32(i) == 0x54455830L && d.be32(i + 0x24) > 64) d.put32(i + 0x24, 3); i += 4 }
        return d
    }
    private fun dds(w: Int, h: Int): ByteArray {
        val d = ByteArray(128 + (w + 3) / 4 * ((h + 3) / 4) * 8)
        fun le(o: Int, v: Int) { for (k in 0 until 4) d[o + k] = (v ushr (8 * k)).toByte() }
        latin1("DDS ").copyInto(d); le(4, 124); le(12, h); le(16, w); le(28, 1); le(76, 32); latin1("DXT1").copyInto(d, 84)
        return d
    }

    private val packs: Map<String, () -> Pair<ByteArray, Boolean>> by lazy {
        val game = FolderGame(Golden.root!!, true)
        val zone = java.time.ZoneId.systemDefault()
        val meta = jo("id" to "uji", "name" to "Uji", "version" to "1.0", "author" to "uji", "bases" to jo("any" to true, "tested" to listOf("jp")))
        fun one(p: String, edit: (Arc) -> Unit, noGame: Boolean = false, bytes: (ByteArray) -> ByteArray = { it }): () -> Pair<ByteArray, Boolean> = {
            val arc = Arc.parse(Golden.read(p)); edit(arc)
            bytes(Sb3umod.buildPackage(meta, linkedMapOf(p to arc), game, copies = false, zone = zone).bytes) to noGame
        }
        fun first(a: Arc, t: Int) = a.members.first { it.type == t }
        val M = D + "pl008_model_2p.arc"
        val texel: (Arc) -> Unit = { a -> val m = first(a, ArcTypes.TEX); val d = m.data.copyOf(); d[0x200] = (d[0x200].toInt() xor 1).toByte(); m.setData(d) }
        fun rmd(fn: (ByteArray) -> ByteArray): (Arc) -> Unit = { a -> val m = first(a, ArcTypes.RMD); m.setData(fn(m.data.copyOf())) }
        fun lmt(fn: (ByteArray) -> ByteArray): (Arc) -> Unit = { a -> val m = first(a, ArcTypes.LMT); m.setData(fn(m.data.copyOf())) }
        mapOf(
            "texel" to one(M, texel), "texel, no game" to one(M, texel, true),
            "cut off" to one(M, texel) { it.copyOf(it.size - 40) },
            "damaged" to one(M, texel) { b -> b.copyOf().also { it[b.size shr 1] = (it[b.size shr 1].toInt() xor 0xFF).toByte() } },
            "draw count" to one(M, rmd { d -> d.put32(0x28, d.s32(0x28) - 1); d }),
            "model cut" to one(M, rmd { d -> d.copyOf(d.size - 0x4000) }),
            "joint gone" to one(M, rmd { d -> d[0x35] = 0xFF.toByte(); d }),
            "texture gone" to one(M, { a -> a.members.removeAt(a.members.indexOfFirst { it.type == ArcTypes.TEX }) }),
            "model twice as big" to one(M, rmd { d -> d.copyOf(d.size * 4 + 200000) }),
            "motion cut" to one(D + "pl008_def.arc", lmt { d -> d.copyOf(d.size - 0x3000) }),
            "motion emptied" to one(D + "pl008_def.arc", lmt { d -> val l = LmtDoc.read(d); l.slots[l.slots.indexOfFirst { it != null }] = null; LmtDoc.write(l) }),
            "effect gone" to one(D + "pl008_def.arc", { a -> a.members.removeAt(a.members.indexOfFirst { it.type == ArcTypes.EFL }); val m = first(a, ArcTypes.ECO); m.setData(m.data + 0) }),
            "added member" to one(M, { a -> val m = first(a, ArcTypes.TEX); a.members.add(Member("model\\baru", ArcTypes.TEX, m.flags, data = m.data.copyOf(m.data.size shr 1))); a.members.add(Member("aneh/nama", 0x12345678, m.flags, data = ByteArray(20) { 7 })) }),
            "xfs cut" to one(EV, { a -> val m = a.members.first { Xfs.isXfs(it.data) }; m.setData(m.data.copyOf(m.data.size - 9)) }),
        )
    }

    @Test fun matchesWeb() = Golden.check("verify") { id ->
        val part = id.split('|')
        when (part[0]) {
            "arc" -> {
                val arc = Arc.parse(Golden.read(part[1])); val info = HashMap<String, Verify.Look>(); val out = ArrayList<Any?>()
                for (m in arc.members) { val l = ArrayList<Any?>(); info[m.key] = Verify.checkMember(m.type, m.data, m.data) { a, b, c -> l.add(listOf(a, b, c)) }; if (l.isNotEmpty()) out.add(listOf(m.name, l)) }
                fun whole(a: Arc) = ArrayList<Any?>().also { l -> Verify.checkArc(a, arc, info, 0, shared) { q, w, e, r -> l.add(if (r == null) listOf(q, w, e) else listOf(q, w, e, r)) } }
                val less = Arc.parse(Golden.read(part[1])); less.members.removeAt(1)
                jo("members" to arc.members.size, "out" to out, "whole" to whole(arc), "lost" to whole(less))
            }
            "fuzz" -> {
                val m = Arc.parse(Golden.read(part[1])).get(part[2], part[3].toLong().toInt())!!
                (1..part[4].toInt()).map { seed ->
                    val l = ArrayList<List<String>>(); val d = fuzz(m.data, seed)
                    Verify.checkMember(m.type, d, if (seed % 3 != 0) m.data else null) { a, b, c -> l.add(listOf(a, b, c)) }
                    listOf(l.joinToString(" ") { it[0].take(1) + ":" + it[1] }, sha256Hex(Json.stringify(l)).take(12))
                }
            }
            "pictures" -> {
                val png = Gltf.encodePng(ByteArray(64 * 64 * 4) { 200.toByte() }, 64, 64); val A = "textures/tex1_64x64_0123456789abcdef_14"
                val pics = arrayListOf("$A.png" to png, "textures/tex1_32x64_0123456789abcdef_14.png" to png, "textures/tex1_24x24_0123456789abcdef_14.png" to png, "textures/x.png" to png)
                for (seed in 1..40) pics.add((if (seed % 5 != 0) "$A.png" else "$A.dds") to fuzz(if (seed % 5 != 0) png else dds(64, 64), seed))
                pics.add("$A.dds" to dds(64, 64)); pics.add("$A.dds" to dds(9000, 16)); pics.add("$A.dds" to dds(64, 64).copyOf(900))
                pics.map { (n, d) -> val l = ArrayList<Any?>(); val mem = Verify.checkPicture(n, d) { a, b, c -> l.add(listOf(a, b, c)) }; listOf(mem, l) }
            }
            else -> {
                val (bytes, noGame) = packs.getValue(part[1])()
                val r = VerifyRun.run(bytes, if (noGame) null else FolderGame(Golden.root!!, true)); val a = r.answer
                @Suppress("UNCHECKED_CAST") val man = try { Json.parse(String(Fflate.unzip(bytes).getValue("mod.json"), Charsets.UTF_8)) as Map<String, Any?> } catch (e: Exception) { emptyMap() }
                jo("result" to r.toJson(), "answer" to jo("level" to a.level, "title" to a.title, "text" to a.text, "list" to a.list.map { jo("what" to it.what, "todo" to it.todo) }, "more" to a.more),
                    "heavy" to Verify.heavyModels(man).map { jo("model" to it.model, "times" to it.times, "ratio" to it.ratio, "member" to it.member, "paths" to it.paths) },
                    "report" to Verify.reportText(r, "2026-12-24 01:02"))
            }
        }
    }

    /** tools/modstudio/verify_hang.mjs: a thousand empty columns that each claim a million values */
    @Test fun aHangBecomesAFinding() {
        assumeTrue(Golden.root != null)
        val game = FolderGame(Golden.root!!, true); val arc = Arc.parse(Golden.read(EV)); val m = arc.members.first { Xfs.isXfs(it.data) }
        val P = 1000; val name = latin1("x\u0000"); val at = 0x10 + ((4 + 8 + 0x38 * P + name.size + 3) and 3.inv()); val d = ByteArray(at + 8 + 4 * P)
        latin1("\u0000SFX").copyInto(d); d.put16(4, 8); d.put32(8, 1); d.put32(12, at - 0x10); d.put32(0x10, 4); d.put32(0x14, Xfs.schema(m.data).classes[0].hash); d.put16(0x18, P shl 1)
        for (i in 0 until P) { val p = 0x1C + 0x38 * i; d.put32(p, 12 + 0x38 * P); d[p + 4] = 99 }
        name.copyInto(d, 0x1C + 0x38 * P); d.put16(at, 0x8000); d.put32(at + 4, 4 + 4 * P)
        for (i in 0 until P) d.put32(at + 8 + 4 * i, 1000000)
        m.setData(d)
        val meta = jo("id" to "uji-macet", "name" to "Uji macet", "version" to "1.0", "author" to "uji", "bases" to jo("any" to true, "tested" to listOf("jp")))
        val bytes = Sb3umod.buildPackage(meta, linkedMapOf(EV to arc), game, copies = false).bytes
        val r = VerifyRun.run(bytes, game)
        assertEquals("crash", r.verdict); assertFalse(r.complete); assertEquals(sha256Hex(bytes), r.sha256)
        assertTrue(r.findings.any { it.code == "MACET" && "evm001_00.arc" in it.where })
        // and a check that stands still is given up after the limit
        val t = System.nanoTime()
        val slow = VerifyRun.run(bytes, game, timeout = 300, check = { w -> w.onProgress("di sini"); Thread.sleep(20000); Verify.verifyPackage(bytes, game, w) })
        assertTrue((System.nanoTime() - t) / 1e9 < 5)
        assertEquals(listOf("MACET" to "di sini"), slow.findings.map { it.code to it.where })
    }

    /** the game stops at the loading screen when a file's name gets longer than it has room for (sb3umod.js longNames): the check says so, whoever made the package */
    @Test fun longNamesOfExtraCharacters() {
        fun run(mod: String, ch: String): VerifyResult {
            val d = byteArrayOf(1); val man = jo("format" to "sb3umod", "format_version" to 2, "game" to "S3HJ08", "id" to mod, "name" to "Uji", "version" to "1.0", "author" to "uji",
                "characters" to listOf(jo("id" to ch, "base" to 2, "costume" to 0, "names" to jo("en" to "Uji"), "voice" to "base", "unlock" to "always", "group" to "mod", "own_names" to true)),
                "files" to listOf(jo("path" to "nativeWii/roster/$mod/$ch/rom/player/pl002/pl002_model_2p.arc", "kind" to "file", "op" to "add", "dst_size" to 1, "dst_sha1" to sha1Hex(d), "payload" to "payload/p.bin")))
            return VerifyRun.run(Fflate.zip(listOf("mod.json" to Json.stringify(man, 1).toByteArray(Charsets.UTF_8), "payload/p.bin" to d).map { (n, b) -> Fflate.ZipEntry(n, b, 6, Sb3umod.MTIME) }), null)
        }
        assertTrue("JALUR_PANJANG" in run("sasuke-uchiha-2mp4", "sasuke_uchiha").findings.map { it.code })
        assertTrue(run("sasuke-2mp4", "sasuke").findings.none { it.code == "JALUR_PANJANG" })
    }

    @Test fun heavyModelsFromManifest() {
        fun m(member: String, src: Int, dst: Int, type: String = "58a15856") = jo("member" to member, "type" to type, "op" to "patch", "src_size" to src, "dst_size" to dst)
        fun got(vararg x: Any?) = Verify.heavyModels(jo("files" to listOf(jo("path" to "a.arc", "kind" to "arc", "members" to x.toList()), jo("path" to "b.bin", "kind" to "file", "op" to "add")))).joinToString("; ") { "${it.model} ${jsNum(it.times)} ${jsNum(it.ratio)}" }
        assertEquals("w 20 0.1; pl024 6.5 0.3", got(m("model\\pl\\pl024", 100000, 650000), m("w", 20000, 400000), m("pl024", 100000, 500000)))
        assertEquals("", got(m("a", 400000, 1100000), m("b", 1000, 100000), m("c", 1000, 900000, "241f5deb"), jo("member" to "d", "type" to "58a15856", "op" to "add", "dst_size" to 900000)))
    }
}
