package io.github.dezer04.sb3umodstudio.core

import io.github.dezer04.sb3umodstudio.core.studio.Chars
import io.github.dezer04.sb3umodstudio.core.studio.ModForm
import io.github.dezer04.sb3umodstudio.core.studio.ModOptions
import io.github.dezer04.sb3umodstudio.core.studio.ModPackage
import io.github.dezer04.sb3umodstudio.core.studio.SoundPanel
import io.github.dezer04.sb3umodstudio.core.studio.SoundParams
import io.github.dezer04.sb3umodstudio.core.studio.SoundWork
import io.github.dezer04.sb3umodstudio.core.studio.Studio
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/** what the Suara panel works out (suara.js), and how a sound comes in: files in pieces, samples in mapped files */
class SoundPanelTest {
    private fun temp(): File = Files.createTempDirectory("suara").toFile().also { it.deleteOnExit() }
    private fun read(t: SoundTrack) = FloatArray(t.size).also { t.read(0, it, 0, t.size) }

    @Test fun words() {
        assertEquals("3,7 dtk", SoundPanel.time(3.72)); assertEquals("0,0 dtk", SoundPanel.time(0.0)); assertEquals("1:00", SoundPanel.time(60.0)); assertEquals("4:57", SoundPanel.time(297.4)); assertEquals("2:00", SoundPanel.time(119.6))
        assertEquals("1 KB", SoundPanel.size(300)); assertEquals("977 KB", SoundPanel.size(999_999)); assertEquals("1,4 MB", SoundPanel.size(1_500_000)); assertEquals("64,0 MB", SoundPanel.size(64L shl 20))
        assertEquals("Sanada Yukimura · 12 dari 300 suara · di mod: 2 suara, 1,4 MB", SoundPanel.count("voice", "pl001", 12, 300, 2, 1_500_000))
        assertEquals("91 lagu", SoundPanel.count("music", "pl001", 91, 91, 0, 0)); assertEquals("", SoundPanel.count("event", null, 0, 0, 0, 0))
        assertNull(SoundPanel.full(50L shl 20)); assertTrue(SoundPanel.full(56L shl 20)!!.endsWith("Sudah hampir penuh.")); assertTrue(SoundPanel.full(65L shl 20)!!.contains("terlalu besar"))
        assertNull(SoundPanel.overLimit(64L shl 20)); assertEquals("Suara di mod ini sudah 65,0 MB. Batas Mod Library 64 MB, jadi mod ini belum bisa dikirim ke sana.", SoundPanel.overLimit(65L shl 20))
        assertEquals(12.5, SoundPanel.number(" 12,5 ")!!, 0.0); assertEquals(12.5, SoundPanel.number("12.5")!!, 0.0); assertNull(SoundPanel.number("a")); assertNull(SoundPanel.number("")); assertNull(SoundPanel.number("1e999"))
    }

    @Test fun listAndFilter() {
        assumeTrue(Golden.root != null)
        val g = FolderGame(Golden.root!!, true)
        val voice = SoundPanel.list(g, "voice", "pl001"); val music = SoundPanel.list(g, "music", null); val event = SoundPanel.list(g, "event", "pl001")
        assertTrue(voice.size > 200 && music.size > 60 && event.size > 100)
        assertEquals(emptyList<Any>(), SoundPanel.list(g, "voice", null))
        for ((rows, order) in listOf(voice to SoundList.VOICE_GROUPS, music to SoundList.MUSIC_GROUPS, event to SoundList.EVENT_GROUPS)) { val at = rows.map { order.indexOf(it.group) }; assertEquals(at.sorted(), at); assertEquals(rows.size, rows.map { it.path }.toSet().size) }
        fun find(q: String, group: String = "") = SoundPanel.filter(voice, q, group, "pl001", setOf(SoundTest.V)).map { it.file }
        // "001" means the line, not the character's own number in every file name
        assertTrue(find("001").let { SoundTest.V.substringAfterLast('/').dropLast(5) in it && it.size < voice.size / 10 })
        assertEquals(voice.size, find("").size); assertTrue(find("3h001").size > voice.size / 2); assertTrue(find("3h001_001").contains("3h001_001"))
        assertEquals(listOf("3h001_001"), find("", SoundPanel.NEW)); assertEquals(emptyList<String>(), find("xyz"))
        assertTrue(SoundPanel.filter(music, "SANADA", "", null, emptySet()).any { it.path == SoundTest.M })
        val groups = SoundPanel.groups(event, "event", "pl001")
        assertEquals("" to "Semua", groups.first()); assertEquals(SoundPanel.MINE to "Cerita Sanada Yukimura", groups[1]); assertEquals(SoundPanel.NEW to "Yang diganti", groups.last())
        val mine = SoundPanel.filter(event, "", SoundPanel.MINE, "pl001", emptySet()); assertTrue(mine.isNotEmpty() && mine.all { it.name.pl == "pl001" })
        assertTrue(SoundPanel.groups(music, "music", "pl001").none { it.first == SoundPanel.MINE })
        val i = Dspw.info(g.peek(listOf(SoundTest.M), Dspw.PEEK)[SoundTest.M])!!
        assertTrue(SoundPanel.about(music.first { it.path == SoundTest.M }.name, i).let { it.startsWith("Musik · bgm_bs001_sanada · ") && " · stereo · berulang dari " in it })
    }

    private val line = Dspw.Info(0, 40000, 32000, 1, null); private val song = Dspw.Info(0, 3200000, 32000, 2, Dspw.Loop(320000, 3100000))
    private fun info(samples: Int, cut: Int = 0, padded: Int = 0, limited: Double = 0.0, loud: Double = -20.0, loop: Dspw.Loop? = null) = Pcm.Result(emptyList(), loop, Pcm.Info(cut, padded, limited, 0, samples, samples / 32000.0, -3.0, loud))

    @Test fun settings() {
        val v = SoundWork("voice", line, "a.mp3", 90000, Pcm.Range(5000, 60000), false)
        assertTrue(v.trimmed); assertEquals(SoundParams(5000, 60000, from = 5000), v.first); assertTrue(v.fixed(v.first)); assertEquals(45000, v.last(v.first))
        v.cut(v.first.copy(gain = 3.0)).let { assertEquals(listOf(5000, 60000, 3.0, 40000, null, null, true), listOf(it.start, it.end, it.gain, it.length, it.loop, it.loopFrom, it.smooth)) }
        assertEquals(59900, v.start(v.first, 80000).start); assertEquals(0, v.start(v.first, -5).start); assertEquals(90000, v.end(v.first, 95000).end); assertEquals(5100, v.end(v.first, 10).end)
        assertEquals("0,156", v.field(5000)); assertEquals("1,875", v.field(60000)); assertEquals("0", v.field(0)); assertEquals("1", v.field(32000)); assertEquals(5000, v.samplesOf(0.15625))
        assertEquals(Dspw.size(40000, 1), v.bytes(v.first))

        val m = SoundWork("music", song, "lagu.ogg", 6400000, Pcm.Range(100, 6000000), false)
        assertTrue(!m.trimmed); assertEquals(SoundParams(0, 6400000, loopOn = true, from = 0), m.first)
        val p = m.from(m.first, 640000)
        m.cut(p).let { assertEquals(listOf(null, null, 640000), listOf(it.length, it.loop, it.loopFrom)) }
        m.cut(p.copy(same = true)).let { assertEquals(listOf(3200000, song.loop, null), listOf(it.length, it.loop, it.loopFrom)) }
        assertNull(m.cut(p.copy(loopOn = false)).loopFrom); assertTrue(m.hasFrom(p) && m.hasSeam(p) && !m.hasFrom(p.copy(same = true)) && m.hasSeam(p.copy(same = true)) && !m.hasSeam(p.copy(loopOn = false)))
        assertEquals(700000, m.start(p, 700000).from); assertEquals(299900, m.end(p, 300000).from)
        assertEquals("lagu.ogg · 3:20, berulang dari 20,0 dtk", m.note(p, 200.0)); assertEquals("lagu.ogg · 3:20, berulang dari awal", m.note(m.first, 200.0)); assertEquals("a.mp3 · 1,3 dtk", v.note(v.first, 1.25))
        assertEquals("lagu.ogg · 1:40", m.note(p.copy(same = true), 100.0))

        fun lv(x: Double) = Pcm.Level(-1.0, x)
        assertEquals(4.5, v.matched(v.first, lv(-18.0), lv(-22.4))!!.gain, 0.0); assertEquals(24.0, v.matched(v.first, lv(-10.0), lv(-60.0))!!.gain, 0.0); assertNull(v.matched(v.first, lv(-70.0), lv(-20.0))); assertNull(v.matched(v.first, lv(-20.0), lv(-90.0)))
        fun say(w: SoundWork, q: SoundParams, r: Pcm.Result, orig: Pcm.Level? = lv(-20.0)) = w.hints(q, orig, r).map { (if (it.warn) "! " else "") + it.text }
        assertEquals(listOf("Hening di awal dan akhir sudah dibuang.", "! Lebih panjang dari aslinya: 0,5 dtk terakhir dipotong. Geser Mulai kalau mau bagian lain."), say(v, v.first, info(40000, cut = 15000)))
        assertEquals(listOf("Lebih pendek dari aslinya: 0,3 dtk hening ditambahkan di akhir."), say(v, v.first.copy(start = 5001), info(40000, padded = 10000)))
        assertEquals(listOf("! Volumenya terlalu tinggi: bagian keras ditekan 7 dB supaya tidak pecah. Turunkan sedikit kalau terdengar aneh.", "! Jauh lebih keras dari aslinya. Tekan Samakan volume."), say(m, p, info(4000000, limited = 7.2, loud = -10.0)))
        assertEquals(listOf("! Hampir tidak ada suara di bagian ini."), say(m, p, info(4000000, loud = -60.0)))
        assertEquals(listOf("! Bagian yang diulang hanya 4,0 dtk. Lagu asli mengulang paling pendek setengah menit, yang sependek ini belum dicoba."), say(m, p, info(200000, loop = Dspw.Loop(1000, 129000))))
        assertEquals(listOf("! Lebih panjang dari lagu terpanjang di game (4:57). Belum dicoba, jadi tes dulu di game."), say(m, p, info(32000 * 300)))
        assertEquals(emptyList<String>(), say(m, p.copy(same = true), info(32000 * 300))); assertEquals(20.0, SoundPanel.recordMax("voice", line), 0.0); assertEquals(600.0, SoundPanel.recordMax("music", song), 0.0)
    }

    /** the pieces of a decoder, whatever their size, give the same samples as the whole sound; the samples live in mapped files */
    @Test fun piecesAndStore() {
        val store = SampleStore(temp()); val L = SoundTest.wave32("song", 90000, 3); val R = SoundTest.wave32("speech", 90000, 4)
        fun bring(ch: List<FloatArray>, from: Int, to: Int, want: Int, piece: Int): SoundSource = SoundIn(store, to, want).use { s ->
            var i = 0; while (i < ch[0].size) { val k = minOf(piece, ch[0].size - i); s.put(ch.map { it.copyOfRange(i, i + k) }, k, from); i += k }
            s.done()!!
        }
        val a = bring(listOf(L, R), 44100, 32000, 2, 1152); val b = bring(listOf(L, R), 44100, 32000, 2, 90000)
        assertEquals(Pcm.resampled(90000, 44100, 32000), a.samples); assertEquals(2, a.tracks.size); assertTrue(!a.both)
        for (c in 0 until 2) assertArrayEquals(read(b.tracks[c]), read(a.tracks[c]), 0f)
        val m = bring(listOf(L), 32000, 32000, 2, 4000); assertTrue(m.both && m.tracks.size == 1); assertArrayEquals(L, read(m.tracks[0]), 0f)
        val one = bring(listOf(L, R), 28000, 28000, 1, 777); assertArrayEquals(Pcm.mix(listOf(L, R), 90000, 1)[0], read(one.tracks[0]), 0f)
        // the same result from the mapped files as from arrays
        val cut = Pcm.Cut(100, 60000, 9.0, loopFrom = 20000, smooth = true)
        val x = a.render(cut, { c, n -> store.shorts("hasil$c", n) }); val y = Pcm.render(a.tracks.map { SoundTrack(read(it)) }, 32000, cut)
        assertArrayEquals(Dspw.encode(y.pcm, 32000, y.loop), Dspw.encode(x.pcm, 32000, x.loop))
        assertEquals(Json.stringify(Pcm.loudness(listOf(SoundTrack(L), SoundTrack(L)), 32000, 0, 50000)), Json.stringify(m.level(0, 50000)))
        // a place is used again for a shorter sound, and made anew for a longer one
        val s = store.shorts("tempat", 1000); s.put(0, 77); assertEquals(1000, s.limit()); assertEquals(77, store.shorts("tempat", 500).also { assertEquals(500, it.limit()) }.get(0).toInt()); assertEquals(5000, store.shorts("tempat", 5000).limit())
        assertNull(SoundIn(store, 32000, 2).use { it.done() })
        try { SoundIn(store, 8000, 1, most = 60).use { q -> val z = listOf(FloatArray(80000)); while (true) q.put(z, 80000, 8000) }; fail() } catch (e: IllegalArgumentException) { assertEquals("File ini lebih dari 1 menit, terlalu panjang. Potong dulu sampai di bawah 1 menit.", e.message) }
    }

    private fun wav(kind: Int, bits: Int, ch: Int, rate: Int, data: ByteArray, size: Int = data.size, more: ByteArray = ByteArray(0), ext: Boolean = false): ByteArray = ByteArrayOutputStream().also { o ->
        fun u(v: Int, n: Int) { for (i in 0 until n) o.write(v ushr (8 * i)) }
        val f = if (ext) 40 else 16
        o.write("RIFF".toByteArray()); u(20 + f + more.size + data.size, 4); o.write("WAVE".toByteArray()); o.write(more); o.write("fmt ".toByteArray()); u(f, 4)
        u(if (ext) 0xFFFE else kind, 2); u(ch, 2); u(rate, 4); u(rate * ch * bits / 8, 4); u(ch * bits / 8, 2); u(bits, 2)
        if (ext) { u(22, 2); u(bits, 2); u(3, 4); u(kind, 2); o.write(ByteArray(14)) }
        o.write("data".toByteArray()); u(size, 4); o.write(data)
    }.toByteArray()
    private fun bytes(v: DoubleArray, kind: Int, bits: Int): ByteArray = ByteArray(v.size * bits / 8).also { b ->
        for (i in v.indices) { val at = i * bits / 8
            val x: Long = if (kind == 3) (if (bits == 32) v[i].toFloat().toRawBits().toLong() else v[i].toRawBits()) else if (bits == 8) Math.round(v[i] * 128) + 128 else Math.round(v[i] * (1L shl (bits - 1)))
            for (k in 0 until bits / 8) b[at + k] = (x shr (8 * k)).toByte() } }

    @Test fun wavFiles() {
        val v = DoubleArray(20002) { StrictMath.sin(it / 40.0) * 0.8 }                                  // two channels, 10001 each: more than one piece
        fun take(b: ByteArray): Pair<List<FloatArray>, Int>? { var got: List<ArrayList<Float>>? = null; var rate = 0
            val ok = WavIn.read(ByteArrayInputStream(b)) { ch, n, r -> val g = got ?: ch.map { ArrayList<Float>() }.also { got = it }; rate = r; ch.forEachIndexed { c, x -> for (i in 0 until n) g[c].add(x[i]) } }
            return if (ok) (got ?: emptyList()).map { it.toFloatArray() } to rate else null }
        for ((kind, bits) in listOf(1 to 8, 1 to 16, 1 to 24, 1 to 32, 3 to 32, 3 to 64)) for (ext in listOf(false, true)) {
            val (ch, rate) = take(wav(kind, bits, 2, 44100, bytes(v, kind, bits), more = "LIST".toByteArray() + byteArrayOf(3, 0, 0, 0, 1, 2, 3, 0), ext = ext))!!
            assertEquals(44100, rate); assertEquals(listOf(10001, 10001), ch.map { it.size })
            val eps = if (bits == 8) 0.005 else if (bits == 16) 2e-5 else 2e-7
            for (i in v.indices) assertEquals("$kind $bits $i", v[i], ch[i and 1][i shr 1].toDouble(), eps)
        }
        val d = bytes(v, 1, 16)
        // a recorder that didn't finish its header; a file that stops early
        assertEquals(10001, take(wav(1, 16, 2, 44100, d, size = 0))!!.first[0].size); assertEquals(10001, take(wav(1, 16, 2, 44100, d, size = -1))!!.first[0].size); assertEquals(2500, take(wav(1, 16, 2, 44100, d).copyOf(44 + 10002))!!.first[0].size)
        // left to the phone's own decoders
        assertNull(take(wav(2, 4, 2, 44100, d))); assertNull(take(ByteArray(5000) { it.toByte() })); assertNull(take(ByteArray(3))); assertNull(take("RIFF....WAVE".toByteArray()))
    }

    /**
     * As in the app: a WAV song and a recorded line go through the panel's steps into a mod, and the web's own checker looks
     * at the package (exit 0 = "Aman"). The package stays in <repo>/out/packages for the library's validate.py.
     */
    @Test fun webCheckerSaysSafe() {
        val repo = System.getProperty("sb3u.repo"); val web = repo?.let { File(it, "tools/modstudio/verify_mod.mjs") }
        assumeTrue("no game, node or checker", Golden.root != null && web != null && web.isFile && try { ProcessBuilder("node", "--version").start().waitFor() == 0 } catch (_: Exception) { false })
        val s = Studio(FolderGame(Golden.root!!, true)); val store = SampleStore(temp())
        fun put(path: String, file: ByteArray, name: String, mic: Boolean, set: (SoundWork, SoundParams) -> SoundParams = { _, p -> p }): Pcm.Result {
            val b = s.game.read(path)!!; val i = Dspw.info(b)!!; val o = Dspw.decode(b); val rate = i.rate.toInt(); val orig = Pcm.loudness16(o.pcm, rate)
            val src = SoundIn(store, rate, i.channels.toInt()).use { q -> assertTrue(WavIn.read(ByteArrayInputStream(file)) { ch, n, r -> q.put(ch, n, r) }); q.done()!! }
            val w = SoundWork(SoundList.kindOf(path), i, name, src.samples, src.range, mic); var p = set(w, w.first)
            p = w.matched(p, orig, src.level(p.start, w.last(p)))!!
            val r = src.render(w.cut(p), { c, n -> store.shorts("hasil$c", n) })
            assertTrue("as loud as the original: ${r.info.loud} ${orig.loud}", Math.abs(r.info.loud - orig.loud) < 3)
            println(path.substringAfterLast('/') + ": " + w.note(p, r.info.seconds) + " | " + w.hints(p, orig, r).joinToString(" ") { it.text })
            assertTrue(s.sound.put(path, Dspw.encode(r.pcm, i.rate, r.loop), w.note(p, r.info.seconds)))
            return r
        }
        // 60 s of stereo at 44.1 kHz with a beat, and two seconds of "speech" at 48 kHz with silence around it
        val song = DoubleArray(60 * 44100 * 2) { k -> val i = k shr 1; val t = i / 44100.0; val beat = StrictMath.exp(-(t * 2 % 1) * 6); 0.35 * StrictMath.sin(2 * Math.PI * (if (k and 1 == 0) 220 else 277) * t) + 0.3 * beat * StrictMath.sin(2 * Math.PI * 60 * t) }
        val talk = DoubleArray(4 * 48000) { i -> val t = i / 48000.0; if (t < 1 || t > 3) 0.0 else 0.25 * Math.abs(StrictMath.sin(9 * t)) * (StrictMath.sin(2 * Math.PI * 180 * t) + 0.5 * StrictMath.sin(2 * Math.PI * 720 * t)) }
        val m = put(SoundTest.M, wav(1, 16, 2, 44100, bytes(song, 1, 16)), "lagu-uji.wav", false) { w, p -> w.from(p, w.samplesOf(10.0)) }
        assertEquals(Dspw.Loop(320000, 60L * 32000 - 1), m.loop)
        val v = put(SoundTest.V, wav(1, 24, 1, 48000, bytes(talk, 1, 24)), "rekaman mikrofon", true)
        assertEquals(Dspw.info(s.game.read(SoundTest.V))!!.samples.toInt(), v.info.samples)
        val c = ModPackage.make(s, ModForm("suara-uji", "Suara uji", "1.0", "uji", "Satu lagu dan satu suara karakter, dibuat oleh tes."), ModOptions(), null)
        println(c.notes); assertEquals("ok", c.level); assertTrue(c.notes.any { it.startsWith("Suara: 2 file, ") })
        val f = File(repo, "out/packages").apply { mkdirs() }.let { File(it, "suara-uji-1.0.sb3umod") }; f.writeBytes(c.pkg.bytes)
        val run = ProcessBuilder("node", web!!.path, Golden.root!!.path, f.path, "--json").redirectErrorStream(false).start()
        val text = String(run.inputStream.readBytes(), Charsets.UTF_8); val code = run.waitFor()
        @Suppress("UNCHECKED_CAST") val res = Json.parse(text) as Map<String, Any?>
        println("verify_mod.mjs: exit $code, verdict ${res["verdict"]}, ${(res["findings"] as? List<*>)?.size} findings, ${c.pkg.bytes.size} B")
        assertEquals(0, code); assertEquals(c.verify!!.verdict, res["verdict"]); assertEquals(Json.stringify(c.verify!!.toJson()["findings"]), Json.stringify(res["findings"]))
        assertEquals("Suara Sanada Yukimura: Pertarungan 001", s.sound.line(SoundTest.V)); assertEquals("Sanada Yukimura", Chars.name("pl001"))
    }

    /** five minutes of stereo through everything, by a program that may use 64 MB of heap (a phone gives the app 256 MB or more) */
    @Test fun fiveMinutesInLittleMemory() {
        val dir = temp(); val out = File(dir, "log.txt")
        val p = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").path, "-Xmx64m", "-cp", System.getProperty("java.class.path"), "io.github.dezer04.sb3umodstudio.core.SoundMemory", File(dir, "pcm").path)
            .redirectErrorStream(true).redirectOutput(out).start()
        assertTrue("it takes too long", p.waitFor(240, java.util.concurrent.TimeUnit.SECONDS).also { if (!it) p.destroyForcibly() })
        println(out.readText()); assertEquals(out.readText(), 0, p.exitValue())
        dir.deleteRecursively()
    }
}

object SoundMemory {
    @JvmStatic fun main(a: Array<String>) {
        val store = SampleStore(File(a[0])); val n = 300 * 44100; val piece = 1152; var worst = 0L; val rt = Runtime.getRuntime()
        fun look(what: String, t: Long) { worst = maxOf(worst, rt.totalMemory() - rt.freeMemory()); println("$what: ${(System.nanoTime() - t) / 1000000} ms, heap ${(rt.totalMemory() - rt.freeMemory()) shr 20} of ${rt.maxMemory() shr 20} MB") }
        var t = System.nanoTime(); val L = FloatArray(piece); val R = FloatArray(piece)
        val src = SoundIn(store, 32000, 2).use { s -> var i = 0; while (i < n) { val k = minOf(piece, n - i); for (j in 0 until k) { L[j] = (0.5 * Math.sin((i + j) / 17.0)).toFloat(); R[j] = (0.4 * Math.sin((i + j) / 11.0)).toFloat() }; s.put(listOf(L, R), k, 44100); i += k }; s.done()!! }
        look("bring in", t); check(src.samples == 9600000)
        t = System.nanoTime(); src.range; src.peaks; src.level(0, src.samples); look("measure", t)
        t = System.nanoTime(); val r = src.render(Pcm.Cut(100, 9500000, 8.0, loopFrom = 640000, smooth = true), { c, k -> store.shorts("hasil$c", k) }); look("render", t)
        t = System.nanoTime(); val b = Dspw.encode(r.pcm, 32000, r.loop); look("encode", t)
        t = System.nanoTime(); val d = Dspw.decode(b, { c, k -> store.shorts("asli$c", k) }); look("decode", t); check(d.info.samples == r.pcm[0].limit().toLong() && Dspw.check(b).isEmpty())
        println("5 minutes of stereo: ${b.size} B")
    }
}
