package io.github.dezer04.sb3umodstudio.core

import io.github.dezer04.sb3umodstudio.core.studio.Chars
import io.github.dezer04.sb3umodstudio.core.studio.HeapBlob
import io.github.dezer04.sb3umodstudio.core.studio.SoundEdit
import io.github.dezer04.sb3umodstudio.core.studio.Studio
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.CancellationException

/** Sounds against the web's code: the codec, the song lists, names, editing, packages and what the check says about them. */
class SoundTest {
    companion object {
        /** golden/make_golden.mjs wave() */
        fun wave(kind: String, n: Int, seed: Int = 1): ShortArray {
            var x = (seed.toLong() * 2654435761L).toInt(); if (x == 0) x = 1
            return ShortArray(n) { i ->
                x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
                val r = x.toLong() and 0xFFFFFFFFL
                when (kind) {
                    "noise" -> ((r and 0x7fff) - 16384).toShort()
                    "square" -> if ((i / 50) % 2 != 0) 32767 else -32768
                    "silent" -> 0
                    "speech" -> { val e = maxOf(0.0, StrictMath.sin(i / 1500.0 + seed)); JsMath.roundI(e * (9000 * StrictMath.sin(i / 32.0) + 6000 * StrictMath.sin(i / 6.2) + 3000 * StrictMath.sin(i / 2.35)) + (r % 200) - 100).toShort() }
                    else -> JsMath.roundI(11000 * StrictMath.sin(i / (9.0 + seed)) + 5000 * StrictMath.sin(i / 3.3) * StrictMath.sin(i / 4000.0) + (r % 64)).toShort()
                }
            }
        }
        fun wave32(kind: String, n: Int, seed: Int = 1): FloatArray = wave(kind, n, seed).let { w -> FloatArray(n) { w[it] / 32768f } }
        fun buf(a: ShortArray): ShortBuffer = ShortBuffer.wrap(a)
        fun arr(b: ShortBuffer): ShortArray = ShortArray(b.limit()).also { b.duplicate().apply { position(0) }.get(it) }
        fun sha(b: ShortBuffer): String { val a = arr(b); return sha256Hex(LE.u16(IntArray(a.size) { a[it].toInt() })) }
        const val V = "nativeWii/sound/stream/voice/3h001/data/3h001_001.dspw"
        const val M = "nativeWii/sound/stream/bgm/data/bgm_bs001_sanada.dspw"
        const val C = "nativeWii/sound/stream/event/data/evp000_00.dspw"
        const val ONCE = "nativeWii/sound/stream/bgm/data/bgm_etc005_over.dspw"

        private fun resample(x: FloatArray, from: Int, to: Int, exact: Boolean, piece: Int): FloatArray {
            val out = ArrayList<Float>(); val r = Pcm.Resampler(from, to, exact) { a, n -> for (i in 0 until n) out.add(a[i]) }
            var i = 0; while (i < x.size) { val k = minOf(piece, x.size - i); r.put(x.copyOfRange(i, i + k), k); i += k }
            assertEquals(r.end(), out.size)
            return out.toFloatArray()
        }
    }
    private fun faults(b: ByteArray) = Dspw.check(b).map { jo("level" to it.level, "code" to it.code, "text" to it.text) }

    private class S(val kinds: List<String>, val n: Int, val seed: Int, val rate: Int, val loop: Dspw.Loop? = null, val same: Boolean = false)
    private val sounds: Map<String, S> = LinkedHashMap<String, S>().also { m ->
        for (k in listOf("song", "speech", "noise", "square", "silent")) m["$k|30011"] = S(listOf(k), 30011, 2, 28000)
        for (n in 1..30) m["short|$n"] = S(listOf("song"), n, n, 28000)
        for (a in listOf(0, 1, 2, 13, 14, 15, 27, 9999)) for (e in listOf(39999, 37950)) m["loop|$a|$e"] = S(listOf("song", "speech"), 40000, 5, 32000, Dspw.Loop(a.toLong(), e.toLong()))
        m["same"] = S(listOf("song"), 20000, 6, 32000, Dspw.Loop(400, 19000), same = true); m["long"] = S(listOf("speech"), 700000, 3, 32000)
    }
    private val broken: List<ByteArray> by lazy {
        fun make(l: Dspw.Loop?) = Dspw.encode(listOf(buf(wave("song", 9000, 3)), buf(wave("song", 9000, 4))), 32000, l)
        listOf(make(Dspw.Loop(2999, 8000)), make(null), Dspw.encode(listOf(buf(wave("song", 100, 9))), 28000))
    }

    @Test fun codecNamesAndLists() = Golden.check("suara") { id ->
        val part = id.split('|')
        when (part[0]) {
            "enc" -> {
                val s = sounds.getValue(id.substring(4)); val pcm = s.kinds.mapIndexed { c, k -> buf(wave(k, s.n, s.seed + c)) }.let { if (s.same) it + it[0] else it }
                val b = Dspw.encode(pcm, s.rate.toLong(), s.loop)
                jo("len" to b.size, "sha" to Golden.sha(b), "info" to Dspw.info(b), "coef" to Dspw.read(b).channels[0].coef.toList(), "pcm" to Dspw.decode(b).pcm.map { sha(it) }, "check" to faults(b))
            }
            "broken" -> { val b0 = broken[part[1].toInt()]
                (0 until 0x80 step 2).flatMap { at -> listOf(0, 1, 0x7fff, 0xffff).map { v -> val d = b0.copyOf(); d.put16(at, v); val l = faults(d); listOf(at, v, sha256Hex(Json.stringify(l)).take(10), l.joinToString(" ") { it["code"] as String }) } } }
            "cut" -> { val b0 = broken[part[1].toInt()]; listOf(0, 10, 0x7f, 0x80, 0x90, b0.size - 1).map { faults(b0.copyOf(it)) } }
            "game" -> { val b = Golden.read(part[1]); val d = Dspw.decode(b); jo("info" to d.info, "pcm" to d.pcm.map { sha(it) }, "check" to faults(b), "level" to Pcm.loudness16(d.pcm, d.info.rate.toInt()), "peaks" to Golden.sha(Pcm.peaks16(d.pcm).also { p -> for (i in p.indices) p[i] *= 32768f })) }
            "strq" -> {
                val m = Arc.parse(Golden.read(part[1])).get(part[2], Dspw.STRQ_TYPE)!!; val rows = Dspw.readStrq(m.data); val n = rows[rows.size shr 1].name; val other = Dspw.Info(123456, 9000, 32000, 2, Dspw.Loop(100, 8999))
                val p = Dspw.patchStrq(m.data, n, other)!!
                assertSame(p, Dspw.patchStrq(p, n, other))
                jo("rows" to rows.map { listOf(it.at, it.name, it.values) }, "patched" to Golden.sha(Dspw.patchStrq(m.data, n.uppercase(), other)!!), "none" to Dspw.patchStrq(m.data, "sound\\x", other), "same" to (p !== m.data))
            }
            "names" -> Golden.list(part[1]).filter { it.lowercase().endsWith(".dspw") }.map { listOf(it, SoundList.name(part[1] + "/" + it, Chars::name), SoundList.line(part[1] + "/" + it, Chars::name)) }
            else -> (0 until 30).map { "pl" + it.toString().padStart(3, '0') }.map { pl -> SoundList.voiceDirs(pl).map { v -> listOf(v.dir, listOf("3h041_004.dspw", "3h001_004.dspw", "3h029_ten_1.dspw").map { it.startsWith(v.prefix) }) } }
        }
    }

    private val edits: Map<String, Pair<S, Pcm.Cut>> = run {
        val n = 100000; val song = S(listOf("song", "speech"), n, 4, 32000); val line = S(listOf("speech"), n, 2, 28000); val both = S(listOf("song"), n, 9, 32000, same = true)
        mapOf("as it is" to (song to Pcm.Cut()), "part" to (line to Pcm.Cut(1000, 11000)), "longer" to (line to Pcm.Cut(0, 30000, length = 60000)), "cut" to (line to Pcm.Cut(5000, 90000, length = 30000)),
            "louder" to (line to Pcm.Cut(gain = 14.5)), "louder song" to (song to Pcm.Cut(gain = 20.0)), "no limit" to (song to Pcm.Cut(gain = 20.0, limit = false)), "softer" to (song to Pcm.Cut(gain = -6.5)),
            "loop" to (song to Pcm.Cut(0, 90000, loopFrom = 30000, smooth = true)), "loop, hard" to (song to Pcm.Cut(700, 90000, loopFrom = 30000)), "loop from the start" to (song to Pcm.Cut(500, 60000, loopFrom = 0, smooth = true)),
            "loop near the start" to (song to Pcm.Cut(500, 60000, loopFrom = 520, smooth = true, gain = 12.0)), "loud loop" to (song to Pcm.Cut(0, 90000, loopFrom = 30000, smooth = true, gain = 14.0)), "loud loop from 0" to (both to Pcm.Cut(loopFrom = 0, gain = 9.0, smooth = true)),
            "fixed" to (song to Pcm.Cut(length = 80000, loop = Dspw.Loop(5000, 50000), smooth = true)), "fixed, short part" to (song to Pcm.Cut(end = 30000, length = 80000, loop = Dspw.Loop(5000, 50000), smooth = true, gain = 8.0)),
            "short loop" to (song to Pcm.Cut(0, 4000, loopFrom = 3000, smooth = true, gain = 10.0)), "tiny" to (line to Pcm.Cut(50, 150, gain = 18.0)), "tiny loop" to (song to Pcm.Cut(50, 150, loopFrom = 60, gain = 18.0, smooth = true)),
            "both" to (both to Pcm.Cut(10, 70000, gain = 3.0)), "silent" to (S(listOf("silent"), n, 2, 28000) to Pcm.Cut(gain = 24.0, length = 5000)), "square" to (S(listOf("square", "noise"), n, 4, 32000) to Pcm.Cut(gain = 1.0, loopFrom = 40000)))
    }
    @Test fun editing() = Golden.check("suaraedit", needFiles = false) { id ->
        val part = id.split('|')
        when (part[0]) {
            "resample" -> Golden.sha(resample(wave32("song", part[3].toInt(), 5), part[1].toInt(), part[2].toInt(), true, 777))
            "mix" -> Pcm.mix((1..part[1].toInt()).map { wave32("song", 4000, it) }, 4000, part[2].toInt()).map { Golden.sha(it) }
            "measure" -> {
                val ch = when (part[1]) { "two" -> listOf(7, 8).map { wave32("speech", 90000, it) }; "quiet" -> listOf(FloatArray(70000)); "late" -> listOf(FloatArray(70000) { i -> if (i > 30000 && i < 40000) wave32("song", 1, i)[0] else 0f }); else -> listOf(wave32("speech", 90000, 8)) }
                val t = ch.map { SoundTrack(it) }
                jo("loud" to Pcm.loudness(t, 28000), "part" to Pcm.loudness(t, 28000, 1234, 60000), "range" to Pcm.soundRange(t, 28000), "peaks" to Golden.sha(Pcm.peaks(t)), "few" to Golden.sha(Pcm.peaks(ch.map { SoundTrack(it.copyOf(100)) })))
            }
            else -> {
                val (s, p) = edits.getValue(part[1]); val src = s.kinds.mapIndexed { c, k -> SoundTrack(wave32(k, s.n, s.seed + c)) }
                val r = Pcm.render(src, s.rate, p, both = s.same)
                jo("pcm" to r.pcm.map { sha(it) }, "loop" to r.loop, "info" to r.info)
            }
        }
    }

    /** the resampler of the app works its weights out once per place between two samples: as good as the web's formula */
    @Test fun quickResampling() {
        for ((from, to) in listOf(44100 to 32000, 48000 to 28000, 22050 to 32000, 8000 to 28000, 96000 to 32000)) {
            val x = wave32("song", 60000, 5); val a = resample(x, from, to, true, 5000); val b = resample(x, from, to, false, 1152)
            assertEquals(a.size, b.size); assertEquals(Pcm.resampled(60000, from, to), a.size)
            var most = 0f; for (i in a.indices) most = maxOf(most, Math.abs(a[i] - b[i]))
            assertTrue("$from -> $to: $most", most <= 1.2e-7f)
        }
        val one = resample(wave32("song", 3, 1), 44100, 32000, false, 1); assertEquals(2, one.size)
    }

    // -------------------------------------------------------------------------------------------- whole mods
    private inner class Work { val s = Studio(FolderGame(Golden.root!!, true)); fun swap(p: String, d: ByteArray) { val o = s.sounds.getValue(p); s.sounds[p] = SoundEdit(HeapBlob(d), o.note, o.info) } }
    private val game by lazy { FolderGame(Golden.root!!, true) }
    private fun info(p: String) = Dspw.info(Golden.read(p))!!
    private fun fixed(i: Dspw.Info, n: Int, k: String): ByteArray {
        val r = Pcm.render((1..i.channels.toInt()).map { SoundTrack(wave32(k, n, it)) }, i.rate.toInt(), Pcm.Cut(length = i.samples.toInt(), loop = i.loop))
        return Dspw.encode(r.pcm, i.rate, r.loop)
    }
    private val voice by lazy { fixed(info(V), 20000, "speech") }
    private val track by lazy { fixed(info(C), 90000, "song") }
    private val song by lazy { val rate = info(M).rate; val r = Pcm.render(listOf(3, 4).map { SoundTrack(wave32("song", 300000, it)) }, rate.toInt(), Pcm.Cut(0, loopFrom = 90005, smooth = true)); Dspw.encode(r.pcm, rate, r.loop) }
    private fun two(w: Work) { w.s.sound.put(M, song, "lagu baru"); w.s.sound.put(V, voice, "suara baru") }
    private fun drop(w: Work, vararg p: String) { for (x in p) { w.s.edits.remove(x); w.s.notes.remove(x) } }
    private val T get() = SoundList.MUSIC_TABLES
    private fun flat(n: Int, v: Int) = buf(ShortArray(n) { v.toShort() })
    /** the game's own song with its channels, written again */
    private fun own(samples: Long, loop: Dspw.Loop?, cut: (ByteArray) -> ByteArray): ByteArray { val d = Dspw.read(Golden.read(M)); val n = ((d.info.samples / 14 * 16 + (if (d.info.samples % 14 != 0L) d.info.samples % 14 + 2 else 0) + 1) / 2).toInt()
        return Dspw.write(samples, d.info.rate, loop, d.channels.map { Dspw.Encoded(it.coef, cut(d.bytes.copyOfRange(it.at + 0x60, it.at + 0x60 + n))) }) }

    private val mods: Map<String, (Work) -> Unit> by lazy { mapOf(
        "good" to { w -> w.s.sound.put(V, voice, "suara baru"); w.s.sound.put(C, track, ""); w.s.sound.put(M, song, "lagu baru") },
        "put back" to { w -> two(w); w.s.sound.revert(M); assertTrue(!w.s.sound.put(V, Golden.read(V), "")); w.s.sound.put(C, track, "trek") },
        "resync" to { w -> two(w); drop(w, T[0]); w.s.sound.resync() },
        "own song, other loop" to { w -> val i = info(M); w.s.sound.put(M, own(i.samples, Dspw.Loop(i.loop!!.start + 32000, i.loop!!.end)) { it }, "titik ulang") },
        "own song, cut" to { w -> w.s.sound.put(M, own(81000L * 14, null) { it.copyOfRange(8 * 9000, 8 * 90000) }, "") },
        "silent" to { w -> w.s.sound.put(ONCE, Dspw.encode(listOf(flat(4000000, 0), flat(4000000, 0)), 32000), "") },
        "clipped" to { w -> val i = info(V); w.s.sound.put(V, Dspw.encode(listOf(buf(wave("square", i.samples.toInt(), 1))), i.rate), "") },
        "no lists" to { w -> two(w); drop(w, T[0], T[1]) }, "one list" to { w -> two(w); drop(w, T[1]) }, "lists alone" to { w -> two(w); w.s.sounds.remove(M) },
        "other length" to { w -> two(w); w.swap(V, Dspw.encode(listOf(flat(9000, 500)), info(V).rate)) },
        "other rate" to { w -> two(w); w.swap(V, Dspw.encode(listOf(buf(wave("song", info(V).samples.toInt(), 1))), 44100)) },
        "stereo line" to { w -> two(w); val x = Dspw.decode(voice).pcm[0]; w.swap(V, Dspw.encode(listOf(x, x), info(V).rate)) },
        "not a sound" to { w -> two(w); w.swap(V, ByteArray(5000) { (it * 7919).toByte() }) }, "cut file" to { w -> two(w); w.swap(M, song.copyOf(song.size shr 1)) },
        "loop past the end" to { w -> two(w); w.swap(M, song.copyOf().also { it.put32(0x14, 0x895440) }) }, "loop state" to { w -> two(w); w.swap(M, song.copyOf().also { it[0x67] = (it[0x67].toInt() xor 255).toByte() }) },
        "broken list" to { w -> two(w); val m = w.s.edits.getValue(T[0]).members.first { it.type == Dspw.STRQ_TYPE }; m.setData(m.data.copyOf().also { it.put32(8, 0x15f90) }) },
        "no game" to { w -> two(w) },
    ) }
    private val meta get() = jo("id" to "uji-suara", "name" to "Uji Suara", "version" to "1.0", "author" to "uji", "description" to "Uji", "bases" to jo("any" to true, "tested" to listOf("jp")))
    private fun build(w: Work) = Sb3umod.buildPackage(meta, w.s.edits, w.s.game, heads = { emptyMap() }, whole = w.s.sounds.mapValues { (_, e) -> e.data::bytes })

    @Test fun packagesMatchWeb() = Golden.check("suarapaket") { id ->
        val w = Work(); mods.getValue(id)(w)
        val pkg = build(w); val v = VerifyRun.run(pkg.bytes, if (id == "no game") null else game); val a = v.answer
        val applied = if (id == "good") Sb3umod.applyPackages(game, listOf(Sb3umod.readPackage(pkg.bytes))).let { r -> listOf(r.files.map { (p, d) -> listOf(p, Golden.sha(d)) }, r.create, Golden.sha(Sb3umod.riivolutionZip(r.files, r.create))) } else null
        jo("len" to pkg.bytes.size, "sha" to Golden.sha(pkg.bytes), "manifest" to pkg.manifest,
            "rows" to w.s.changeRows().map { f -> jo("path" to f.path, "file" to f.file, "rows" to f.rows.map { r -> jo("key" to r.key, "name" to r.name, "type" to (r.type.toLong() and 0xFFFFFFFFL), "note" to r.note) }).also { o -> f.sound?.let { o["sound"] = it } } },
            "size" to w.s.sound.bytes, "result" to v.toJson(), "answer" to jo("level" to a.level, "title" to a.title, "text" to a.text, "list" to a.list.map { jo("what" to it.what, "todo" to it.todo) }, "more" to a.more),
            "report" to Verify.reportText(v, "2026-12-24 01:02"), "applied" to applied)
    }

    /** one undo step each, with the song lists in it; the change list's own button; a package opened again */
    @Test fun historyAndOpening() {
        org.junit.Assume.assumeTrue(Golden.root != null)
        val w = Work(); val s = w.s
        two(w)
        assertEquals(listOf("Musik: Sanada Yukimura", "Suara Sanada Yukimura: Pertarungan 001"), s.history.undo.map { it.label })
        assertEquals(setOf(M, T[0], T[1]), s.history.undo[0].paths); assertEquals(setOf(V), s.history.undo[1].paths)
        assertEquals(2 to 2, s.changeCounts())
        s.history.undo(); s.history.undo(); assertTrue(!s.hasEdits)
        s.history.redo(); s.history.redo(); assertEquals(setOf(T[0], T[1]), s.edits.keys); assertEquals(2, s.sounds.size)
        val bytes = build(w).bytes
        assertEquals("Suara asli dikembalikan.", s.revertChange(M, null)); assertTrue(s.edits.isEmpty()); assertEquals(setOf(V), s.sounds.keys)
        val b = Work(); val o = io.github.dezer04.sb3umodstudio.core.studio.ModPackage.open(b.s, bytes)
        assertEquals(4, o.files); assertEquals("dari paket uji-suara 1.0", b.s.sounds.getValue(M).note); assertEquals(1, b.s.history.undo.size)
        assertEquals(sha256Hex(bytes), sha256Hex(build(b).bytes))
        // a song list put back by itself gets the song again
        b.s.revertChange(T[0], null); assertEquals(setOf(T[0], T[1]), b.s.edits.keys)
    }

    @Test fun progressAndCancel() {
        val x = listOf(buf(wave("song", 600000, 3)), buf(wave("speech", 600000, 4))); val me = Thread.currentThread(); val seen = ArrayList<Double>()
        val a = Dspw.encode(x, 32000) { assertSame(me, Thread.currentThread()); seen.add(it) }
        assertTrue(seen.isNotEmpty() && seen == seen.sorted() && seen.last() <= 1.0)
        assertArrayEquals(a, Dspw.encode(x, 32000)); assertTrue(Dspw.snr(a, x) > 20)
        try { Dspw.encode(x, 32000) { throw CancellationException("batal") }; fail() } catch (e: CancellationException) { assertEquals("batal", e.message) }
        assertTrue(Thread.getAllStackTraces().keys.none { it.name.startsWith("suara-") && it.isAlive })
        // the same from a buffer that is not an array
        val direct = x.map { b -> java.nio.ByteBuffer.allocateDirect(b.limit() * 2).order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().also { d -> d.put(arr(b)); d.position(0) } }
        assertArrayEquals(a, Dspw.encode(direct, 32000))
        val f = java.nio.ByteBuffer.allocateDirect(400000).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().also { d -> d.put(wave32("song", 100000, 4)); d.position(0) }
        assertEquals(sha(Pcm.render(listOf(SoundTrack(f)), 32000, Pcm.Cut(100, gain = 12.0)).pcm[0]), sha(Pcm.render(listOf(SoundTrack(FloatBuffer.wrap(wave32("song", 100000, 4)))), 32000, Pcm.Cut(100, gain = 12.0)).pcm[0]))
    }

    /** how long a song takes on this PC (the report's numbers): 100 s of stereo from 44.1 kHz, and what it needs of the heap */
    @Test fun speedAndMemory() {
        val n = 100 * 44100; val rate = 32000; val out = ArrayList<FloatBuffer>()
        val t0 = System.nanoTime()
        for (c in 0 until 2) { val x = wave32(if (c == 0) "song" else "speech", n, 3 + c); val d = FloatBuffer.allocate(Pcm.resampled(n.toLong(), 44100, rate)); val t = System.nanoTime(); val r = Pcm.Resampler(44100, rate) { a, k -> d.put(a, 0, k) }; r.put(x, n); r.end(); d.position(0); out.add(d); println("resample channel $c: ${(System.nanoTime() - t) / 1000000} ms") }
        for (round in 0 until 3) {
            val t1 = System.nanoTime(); val r = Pcm.render(out.map { SoundTrack(it) }, rate, Pcm.Cut(0, loopFrom = 320000, smooth = true, gain = 9.0))
            val t2 = System.nanoTime(); val b = Dspw.encode(r.pcm, rate.toLong(), r.loop)
            val t3 = System.nanoTime(); val q = Dspw.snr(b, r.pcm); val t4 = System.nanoTime()
            println("100 s stereo: render ${(t2 - t1) / 1000000} ms, encode ${(t3 - t2) / 1000000} ms, listen back ${(t4 - t3) / 1000000} ms, ${b.size} B, ${jsFixed(q, 1)} dB")
        }
        println("all ${(System.nanoTime() - t0) / 1000000} ms, ${Runtime.getRuntime().availableProcessors()} processors")
    }
}
