// The Suara panel at work (suara.js): lists the game's sounds, plays them, takes in a file or a recording, renders the
// result for the settings as they are, and puts it into the mod. Decoding, rendering and encoding run on a thread of
// their own (the web's sound-worker.js), one after the other; the studio's thread only gets the finished file. Nothing of
// sound/ is read before the panel is opened. All methods are called on the main thread.
package io.github.dezer04.sb3umodstudio.sound

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.lazy.LazyListState
import io.github.dezer04.sb3umodstudio.Host
import io.github.dezer04.sb3umodstudio.core.Dspw
import io.github.dezer04.sb3umodstudio.core.Game
import io.github.dezer04.sb3umodstudio.core.Pcm
import io.github.dezer04.sb3umodstudio.core.SoundIn
import io.github.dezer04.sb3umodstudio.core.SoundList
import io.github.dezer04.sb3umodstudio.core.SoundSource
import io.github.dezer04.sb3umodstudio.core.studio.Blob
import io.github.dezer04.sb3umodstudio.core.studio.Chars
import io.github.dezer04.sb3umodstudio.core.studio.SoundPanel
import io.github.dezer04.sb3umodstudio.core.studio.SoundParams
import io.github.dezer04.sb3umodstudio.core.studio.SoundWork
import io.github.dezer04.sb3umodstudio.core.studio.Studio
import io.github.dezer04.sb3umodstudio.ui.SoundActions
import io.github.dezer04.sb3umodstudio.ui.SoundMod
import io.github.dezer04.sb3umodstudio.ui.SoundOpenUi
import io.github.dezer04.sb3umodstudio.ui.SoundSrcUi
import io.github.dezer04.sb3umodstudio.ui.SoundUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ShortBuffer
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext

class Suara(private val ctx: Context, private val ui: SoundUi, private val scope: CoroutineScope, private val vm: Link) : SoundActions {
    /** what the panel needs from the studio around it */
    interface Link {
        val host: Host?
        val studio: Studio?
        val char: String?
        fun toast(text: String, err: Boolean = false)
        fun fail(e: Throwable, prefix: String = "")
        fun displayName(u: Uri): String
        /** on the studio's thread, one operation after the other; the change list is drawn again after it */
        fun change(errPrefix: String, block: suspend () -> Unit): Job
        fun edited(what: String)
        /** the panel wants the whole height: a list, a drawing and buttons, and the 3D view has nothing to say about them */
        fun roomy(on: Boolean)
    }

    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "suara").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val dir = File(ctx.filesDir, "suara")
    private val store by lazy { sampleStore(File(dir, "sampel")) }
    private val kept by lazy { SoundKeep(File(dir, "mod")) }
    // what a session that was killed left behind
    init { scope.launch(Dispatchers.IO) { dir.listFiles { f -> f.isFile }?.forEach { it.delete() }; kept; store } }
    /** where the studio keeps new sounds */
    fun keep(b: ByteArray): Blob = kept.put(b)
    private val player = SoundPlayer(ctx) { quiet() }

    /** a sound with its samples */
    private class Snd(val pcm: List<ShortBuffer>, val rate: Int, val loop: Dspw.Loop?)
    private class Orig(val snd: Snd, val level: Pcm.Level, val peaks: FloatArray)
    /** the sound that is open */
    private class Open(val path: String, val name: SoundList.Name) {
        var info: Dspw.Info? = null; var orig: Orig? = null
        var src: SoundSource? = null; var work: SoundWork? = null
        var out: Pcm.Result? = null; var job: Deferred<Pcm.Result>? = null; var timer: Job? = null
        var loading = false; var encoding = false; @Volatile var stop = false
    }
    @Volatile private var E: Open? = null
    private var rec: SoundRecorder? = null
    private var recTimer: Job? = null
    private var shown = false
    private var listRun: Job? = null
    private var listed: List<Any?>? = null              // what the list on the screen belongs to
    private var playRun: Job? = null

    // ---------------------------------------------------------------------------------------------- playing (one at a time)
    private fun quiet() {
        playRun?.cancel(); playRun = null
        player.stop(); ui.playing = null; ui.waiting = null
    }
    private class Play(val from: Int = 0, val count: Long = 0, val loop: Boolean = false)
    /** a play button: stops when it is this one, else gets the sound and plays it */
    private fun toggle(id: String, how: (Snd) -> Play = { Play() }, get: suspend () -> Snd?) {
        if (ui.playing == id || ui.waiting == id) { quiet(); return }
        quiet(); ui.waiting = id
        playRun = scope.launch {
            try {
                val s = get(); ensureActive()
                ui.waiting = null
                if (s != null) { val h = how(s); player.play(s.pcm, s.rate, if (h.loop) s.loop else null, h.from, h.count); ui.playing = id }
            } catch (e: CancellationException) { throw e }
            catch (e: Throwable) { Log.w(TAG, "play", e); quiet(); vm.fail(soundTrouble(e), "Suara tidak bisa diputar") }
        }
    }
    override fun place(): Int = player.place()

    /** a file of the game as samples; name: where they are kept (one sound for each name) */
    private suspend fun decode(name: String, wanted: () -> Boolean = { true }, bytes: () -> ByteArray?): Snd = withContext(thread) {
        val c = coroutineContext; val b = bytes() ?: throw IllegalArgumentException(GONE)
        val s = Dspw.decode(b, { k, n -> store.shorts(name + k, n) }) { c.ensureActive(); if (!wanted()) throw CancellationException() }
        Snd(s.pcm, s.info.rate.toInt(), s.info.loop)
    }
    private suspend fun original(e: Open): Orig = e.orig ?: withContext(thread) {
        val g = vm.studio?.game ?: throw IllegalArgumentException(GONE)
        val s = decode("asli", { E === e }) { g.read(e.path) }
        coroutineContext.ensureActive()
        Orig(s, Pcm.loudness16(s.pcm, s.rate), Pcm.peaks16(s.pcm))
    }.also { if (E === e) { e.orig = it; ui.orig = it.peaks } }

    override fun playRow(path: String) {
        val s = vm.studio ?: return; val m = s.sounds[path]
        toggle("row:$path") { decode("daftar") { if (m != null) m.data.bytes() else s.game.read(path) } }
    }
    override fun playOriginal() { val e = E ?: return; toggle("orig", { Play(loop = true) }) { original(e).snd } }
    override fun playMod() { val e = E ?: return; val m = vm.studio?.sounds?.get(e.path) ?: return; toggle("mod", { Play(loop = true) }) { decode("mod") { m.data.bytes() } } }
    override fun playResult() { val e = E ?: return; toggle("result", { Play(loop = true) }) { heard(e) } }
    /** 3 seconds before the jump until 3 seconds after it */
    override fun playSeam() {
        val e = E ?: return
        toggle("seam", { s -> val l = s.loop!!; val from = maxOf(0L, l.end - 3L * s.rate); Play(from.toInt(), l.end - from + 3L * s.rate, true) }) { heard(e)?.takeIf { it.loop != null } }
    }
    /** a tap on the drawing: from there */
    override fun playFrom(sample: Int) {
        val e = E ?: return; val at = sample - (ui.p ?: return).start
        quiet()
        if (at >= 0) toggle("result", { s -> Play(minOf(at, s.pcm[0].limit() - 1), 0, true) }) { heard(e) }
    }
    private suspend fun heard(e: Open): Snd? = result(e)?.let { Snd(it.pcm, e.work!!.rate, it.loop) }

    // ---------------------------------------------------------------------------------------------- the list
    override fun setKind(k: String) { if (ui.kind == k) return; quiet(); ui.kind = k; ui.group = ""; ui.query = ""; load() }
    override fun setQuery(q: String) { ui.query = q }
    override fun setGroup(g: String) { ui.group = g }
    private fun load() {
        listRun?.cancel()
        val s = vm.studio; val kind = ui.kind; val char = vm.char; listed = null; ui.list = LazyListState()
        ui.char = char; ui.rows = null; ui.empty = ""
        if (s == null || (kind == "voice" && char == null)) {
            ui.rows = emptyList(); ui.empty = if (s != null) "Pilih karakter dulu, nanti suaranya tampil di sini. Musik dan cutscene bisa langsung dibuka." else "Buka file game dulu."; return
        }
        listRun = scope.launch {
            try {
                val (rows, there) = withContext(Dispatchers.IO) { SoundPanel.list(s.game, kind, char).let { it to (it.isNotEmpty() || (kind == "voice" && s.game.soundFiles(SoundList.MUSIC_DIR).isNotEmpty())) } }
                ui.groups = SoundPanel.groups(rows, kind, char)
                if (ui.groups.none { it.first == ui.group }) ui.group = ""
                ui.empty = if (rows.isNotEmpty()) "" else if (there) "${Chars.name(char!!)} tidak punya suara bicara di game ini."
                    else "Folder sound tidak ada di folder game yang dibuka. Buka file RVZ/ISO, atau ekstrak lagi seluruh isi disc."
                ui.rows = rows; listed = listOf(s, kind, char)
                lengths(s.game, rows.map { it.path }.filter { it !in ui.lengths })
            } catch (e: CancellationException) { throw e }
            catch (e: Throwable) { Log.w(TAG, "list", e); if (ui.rows == null) { ui.rows = emptyList(); ui.empty = "Daftar suara tidak bisa dibaca." }; vm.fail(e) }
        }
    }
    /** the lengths come from the first bytes of each file, a few at a time */
    private suspend fun lengths(g: Game, need: List<String>) {
        for (part in need.chunked(48)) {
            val got = withContext(Dispatchers.IO) { val h = g.peek(part, Dspw.PEEK); part.mapNotNull { p -> Dspw.info(h[p])?.let { p to it.seconds } } }
            ui.lengths.putAll(got)
        }
    }

    // ---------------------------------------------------------------------------------------------- one sound
    override fun open(path: String) {
        val s = vm.studio ?: return
        quiet(); drop()
        val e = Open(path, SoundList.name(path, Chars::name)); E = e
        ui.open = SoundOpenUi(path, e.name.title, "Membaca suara…", e.name.kind == "music", e.name.group == SoundList.UNUSED, "", ready = false)
        clear()
        scope.launch {
            try {
                val i = withContext(Dispatchers.IO) { val b = s.game.peek(listOf(path), Dspw.PEEK)[path] ?: throw IllegalArgumentException(GONE); Dspw.info(b) } ?: throw IllegalArgumentException("File suara ini rusak di folder game-mu, jadi tidak bisa dibuka.")
                if (E !== e) return@launch
                e.info = i
                ui.open = SoundOpenUi(path, e.name.title, SoundPanel.about(e.name, i), e.name.kind == "music", e.name.group == SoundList.UNUSED, SoundPanel.lengthRule(e.name.kind, i), ready = true)
                original(e)
            } catch (x: CancellationException) { throw x }
            catch (x: Throwable) { Log.w(TAG, "open", x); if (E === e) { vm.fail(soundTrouble(x)); close() } }
        }
    }
    private fun clear() { ui.pick = ""; ui.pickErr = false; ui.micSettings = false; ui.src = null; ui.p = null; ui.orig = null; ui.hints = emptyList(); ui.progress = null; ui.reading = false }
    /** the open sound is let go, whatever it was doing */
    private fun drop() {
        stopRec(true)
        E?.let { e -> e.stop = true; e.timer?.cancel(); e.job?.cancel() }
        E = null
    }
    override fun close() {
        quiet(); drop(); clear(); ui.open = null
        scope.launch(thread) { if (E == null) store.drop("asli0", "asli1", "mod0", "mod1", "hasil0", "hasil1") }
    }

    // ---------------------------------------------------------------------------------------------- bringing a sound in
    private fun say(t: String, err: Boolean = false) { ui.pick = t; ui.pickErr = err; ui.micSettings = false }
    override fun pickFile() { val e = E ?: return; quiet(); vm.host?.openDocument(arrayOf("audio/*", "application/ogg", "application/x-flac")) { u -> if (u != null && E === e) bring(e, u) } }
    private fun bring(e: Open, u: Uri) {
        val i = e.info ?: return
        if (e.loading) return
        quiet(); e.loading = true; ui.reading = true; say("Membaca suara…")
        scope.launch {
            try {
                val name = withContext(Dispatchers.IO) { vm.displayName(u) }
                val src = withContext(thread) {
                    val into = SoundIn(store, i.rate.toInt(), i.channels.toInt()); val c = coroutineContext
                    try { SoundFiles.read(ctx, u, dir, into) { if (E !== e) throw CancellationException(); c.ensureActive() }; into.done() ?: throw IllegalArgumentException(SoundFiles.UNREADABLE) } finally { into.close() }
                }
                take(e, src, name, false)
            } catch (x: CancellationException) { if (!isActive) throw x }
            catch (x: Throwable) { Log.w(TAG, "bring", x); if (E === e) say(soundTrouble(x).message ?: SoundFiles.UNREADABLE, true) }
            finally { e.loading = false; if (E === e) ui.reading = false }
        }
    }
    /** a decoded sound becomes the new one */
    private suspend fun take(e: Open, src: SoundSource, name: String, mic: Boolean) {
        withContext(thread) { src.range; src.peaks }
        if (E !== e) return
        val w = SoundWork(e.name.kind, e.info!!, name, src.samples, src.range, mic)
        original(e)
        if (E !== e) return
        e.src = src; e.work = w; e.out = null
        ui.src = SoundSrcUi(w, src.peaks); ui.hints = emptyList(); say("")
        changed(w.first)
        match(e, true)
    }

    override fun record() {
        val e = E ?: return
        rec?.let { it.stop(); return }
        val h = vm.host ?: return
        if (e.loading || e.info == null) return
        quiet()
        if (!h.hasMicrophone()) say("Izinkan mikrofon di jendela kecil dari Android…")
        h.askMicrophone { ok, again ->
            if (E !== e || rec != null) return@askMicrophone
            if (ok) record(e)
            else if (again) say("Mikrofon tidak diizinkan. Kalau mau merekam, tekan Rekam lagi lalu izinkan. Atau pilih file suara.", true)
            else { say("Mikrofon tidak diizinkan. Kalau mau merekam, izinkan mikrofon untuk aplikasi ini di setelan HP, lalu tekan Rekam lagi. Atau pilih file suara.", true); ui.micSettings = true }
        }
    }
    override fun openSettings() { vm.host?.openAppSettings() }
    private fun record(e: Open) {
        val i = e.info!!
        val into = try { SoundIn(store, i.rate.toInt(), i.channels.toInt()) } catch (x: Exception) { say(soundTrouble(x).message ?: SoundRecorder.EMPTY, true); return }
        lateinit var r: SoundRecorder
        r = SoundRecorder(ctx, into, SoundPanel.recordMax(e.name.kind, i)) { src, bad ->
            if (rec === r) { rec = null; recTimer?.cancel(); ui.recording = false }
            if (E !== e) return@SoundRecorder
            if (src != null) {
                e.loading = true; ui.reading = true; say("Membaca suara…")
                scope.launch {
                    try { take(e, src, "rekaman mikrofon", true) } catch (x: CancellationException) { throw x }
                    catch (x: Throwable) { Log.w(TAG, "take", x); if (E === e) say(soundTrouble(x).message ?: SoundRecorder.EMPTY, true) }
                    finally { e.loading = false; if (E === e) ui.reading = false }
                }
            } else if (bad != null) say(bad, true) else say("Rekaman dihentikan. Tekan Rekam untuk mengulang.")
        }
        rec = r; ui.recording = true
        val own = if (e.name.kind == "music") "" else " (aslinya ${SoundPanel.time(i.seconds)})"
        recTimer = scope.launch { while (isActive) { say("Merekam… ${SoundPanel.time(r.seconds)}$own"); delay(100) } }
        r.start()
    }
    private fun stopRec(drop: Boolean) { rec?.stop(drop) }

    // ---------------------------------------------------------------------------------------------- editing it
    override fun other() {
        val e = E ?: return; if (e.encoding) return
        quiet(); e.timer?.cancel(); e.job?.cancel(); e.job = null; e.src = null; e.work = null; e.out = null
        ui.src = null; ui.p = null; ui.hints = emptyList(); say("")
    }
    override fun set(p: SoundParams) { changed(p) }
    /** a setting changed: a new result a moment later */
    private fun changed(p: SoundParams) {
        val e = E ?: return; val w = e.work ?: return
        for (id in listOf(ui.playing, ui.waiting)) if (id == "result" || id == "seam") quiet()
        ui.p = w.settle(p)
        e.out = null; e.job?.cancel(); e.job = null; e.timer?.cancel()
        e.timer = scope.launch { delay(250); try { result(e) } catch (x: CancellationException) { throw x } catch (x: Throwable) { Log.w(TAG, "render", x); vm.fail(soundTrouble(x)) } }
    }
    private fun render(src: SoundSource, cut: Pcm.Cut, step: () -> Unit) = src.render(cut, { c, n -> store.shorts("hasil$c", n) }, step)
    /** the finished sound for the settings as they are; null when they changed meanwhile */
    private suspend fun result(e: Open): Pcm.Result? {
        e.out?.let { return it }
        val src = e.src ?: return null; val w = e.work!!; val p = ui.p ?: return null
        val j = e.job?.takeIf { !it.isCancelled } ?: scope.async(thread) { val c = coroutineContext; render(src, w.cut(p)) { c.ensureActive() } }.also { e.job = it }
        val r = try { j.await() } catch (x: CancellationException) { coroutineContext.ensureActive(); return null } catch (x: Throwable) { if (e.job === j) e.job = null; throw x }
        if (E !== e || e.job !== j) return null
        if (e.out == null) { e.out = r; ui.hints = w.hints(p, e.orig?.level, r) }
        return r
    }
    override fun match() { val e = E ?: return; scope.launch { try { match(e, false) } catch (x: CancellationException) { throw x } catch (x: Throwable) { vm.fail(soundTrouble(x)) } } }
    /** the volume that makes the used part as loud as the original */
    private suspend fun match(e: Open, quietly: Boolean) {
        val src = e.src ?: return; val w = e.work ?: return; val orig = e.orig ?: return; val p0 = ui.p ?: return
        val own = withContext(thread) { src.level(p0.start, w.last(p0)) }
        val p = ui.p
        if (E !== e || e.src !== src || p == null) return
        val m = w.matched(p, orig.level, own)
        if (m != null) changed(m) else if (!quietly) vm.toast(w.noMatch(own))
    }

    // ---------------------------------------------------------------------------------------------- into the mod
    override fun apply() {
        val e = E ?: return; val src = e.src ?: return; val w = e.work ?: return; val p = ui.p ?: return; val s = vm.studio ?: return
        if (e.encoding) return
        quiet(); e.encoding = true; e.stop = false; ui.progress = 0f
        scope.launch {
            try {
                val ready = e.out; var told = 0L
                val (bytes, seconds) = withContext(thread) {
                    val step = { if (e.stop) throw CancellationException() }
                    val r = ready ?: render(src, w.cut(p), step)
                    Dspw.encode(r.pcm, w.info.rate, r.loop) { v -> step(); val t = System.nanoTime(); if (t - told > 60_000_000) { told = t; ui.progress = v.toFloat() } } to r.info.seconds
                }
                if (e.stop || E !== e) { if (E === e) vm.toast(STOPPED); return@launch }
                val note = w.note(p, seconds)
                vm.change("Suara tidak bisa disimpan") {
                    val inMod = s.sound.put(e.path, bytes, note)
                    if (inMod) vm.edited(s.sound.line(e.path)) else vm.toast("Hasilnya sama persis dengan aslinya, jadi tidak ada yang berubah.")
                    SoundPanel.overLimit(s.sound.bytes)?.let { vm.toast(it, err = true) }
                }.join()
            } catch (x: CancellationException) { if (!isActive) throw x; if (E === e) vm.toast(STOPPED) }
            catch (x: Throwable) { Log.w(TAG, "encode", x); vm.fail(soundTrouble(x), "Suara tidak bisa disimpan") }
            finally { e.encoding = false; if (E === e) ui.progress = null }
        }
    }
    override fun cancel() { E?.stop = true }
    override fun revert() {
        val e = E ?: return; val s = vm.studio ?: return
        quiet(); vm.change("") { s.sound.revert(e.path); vm.toast("Suara asli dikembalikan.") }
    }

    // ---------------------------------------------------------------------------------------------- the panel's life
    fun enter() {
        shown = true; vm.roomy(true)
        if (E == null && (listed == null || listed != listOf(vm.studio, ui.kind, vm.char))) load()
    }
    /** another tab, another view, the app in the background: no sound and no microphone behind it */
    fun leave() { quiet(); stopRec(true) }
    fun hidden() { shown = false; leave(); vm.roomy(false) }
    fun charChanged() {
        val e = E
        if (e != null && e.name.kind == "voice" && e.src == null) close()
        if (shown && E == null && ui.kind != "music") load()
    }
    /** another game was opened */
    fun reset() {
        listRun?.cancel()
        if (E != null) close() else leave()
        ui.lengths.clear(); listed = null; ui.rows = null; ui.char = null; ui.group = ""; ui.query = ""
        if (shown) load()
    }
    /** what the mod holds now, for the marks in the list */
    fun mods(s: Studio): Map<String, SoundMod> = s.sounds.mapValues { (_, m) -> SoundMod(m.note, m.data.size.toLong(), m.info.seconds) }
    fun finish() { quiet(); drop(); thread.close() }

    private companion object {
        const val TAG = "SB3UMS"
        const val GONE = "File suara tidak ada di game."
        const val STOPPED = "Dibatalkan. Suara di mod tidak berubah."
    }
}
