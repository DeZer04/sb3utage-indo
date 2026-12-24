// The "Suara" tab of Karakter (suara.js): the voice lines of the character that is open, all songs and the cutscene
// tracks; one sound with its own, the new one next to it, the part that is used, its volume and the loop of a song.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dezer04.sb3umodstudio.core.idFixed
import io.github.dezer04.sb3umodstudio.core.studio.SoundPanel
import io.github.dezer04.sb3umodstudio.core.studio.SoundParams
import io.github.dezer04.sb3umodstudio.core.studio.SoundRow
import io.github.dezer04.sb3umodstudio.core.studio.SoundWork
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
fun SuaraPanel(ui: UiState, a: StudioActions) {
    val s = ui.snd
    // a screen that goes dark ends a recording and the song one listens to, and slows the encoder down
    val view = LocalView.current; val awake = s.recording || s.playing != null || s.progress != null
    DisposableEffect(awake) { view.keepScreenOn = awake; onDispose { view.keepScreenOn = false } }
    val open = s.open
    if (open == null) SoundList(s, a.sound) else SoundEditor(s, open, a.sound)
}

// ------------------------------------------------------------------------------------------------ the list
/** a heading, known by the row under it */
private class Head(val text: String, val before: String)

@Composable
private fun SoundList(s: SoundUi, a: SoundActions) {
    val c = LocalStudio.current
    val rows = s.rows; val replaced = s.mods.keys
    val shown = remember(rows, s.query, s.group, s.char, replaced) { SoundPanel.filter(rows ?: emptyList(), s.query, s.group, s.char, replaced) }
    // the headings between the rows
    val lines = remember(shown) { buildList<Any> { var g = ""; for (r in shown) { if (r.group != g) { g = r.group; add(Head(g, r.path)) }; add(r) } } }
    val bytes = s.mods.values.sumOf { it.size }
    LazyColumn(Modifier.fillMaxSize(), s.list, contentPadding = PaddingValues(12.dp)) {
        item("#kepala") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt("Dengarkan suara game, lalu ganti dengan file atau rekamanmu sendiri.", Modifier.weight(1f), size = 13.sp, muted = true)
                    Tip("Belum bisa di sini, menyusul: bunyi efek dan teriakan pendek saat menyerang, suara karakter yang lebih panjang dari aslinya, dan suara tambahan baru.")
                }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, c.line, RoundedCornerShape(10.dp)).background(c.paper)) {
                    for ((k, t) in SoundPanel.KINDS) {
                        val on = s.kind == k
                        Box(Modifier.weight(if (k == "voice") 1.45f else 1f).heightIn(min = 48.dp).background(if (on) c.crimsonWash else Color.Transparent).selectable(on) { a.setKind(k) }, contentAlignment = Alignment.Center) {
                            Text(t, color = if (on) c.crimson else c.ink, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else null, maxLines = 1, softWrap = false)
                        }
                    }
                }
                if (rows != null && rows.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Field("", s.query, "Cari nama atau nomor…", modifier = Modifier.weight(1.55f)) { a.setQuery(it) }
                        Select(null, s.groups, s.group, Modifier.weight(1f)) { a.setGroup(it) }
                    }
                    Txt(SoundPanel.count(s.kind, s.char, shown.size, rows.size, s.mods.size, bytes), size = 12.sp, muted = true)
                    SoundPanel.full(bytes)?.let { Txt(it, size = 12.sp, bold = true, color = c.warn) }
                } else Txt(if (rows == null) "Membaca daftar suara…" else s.empty, size = 13.sp, muted = true)
            }
        }
        items(lines, key = { if (it is SoundRow) it.path else "#" + (it as Head).before }, contentType = { it is SoundRow }) { l ->
            if (l is SoundRow) Line(l, s, a) else Txt((l as Head).text, Modifier.padding(top = 12.dp, bottom = 2.dp), size = 12.sp, bold = true, muted = true)
        }
    }
}

@Composable
private fun Line(r: SoundRow, s: SoundUi, a: SoundActions) {
    val c = LocalStudio.current; val m = s.mods[r.path]; val id = "row:" + r.path; val on = s.playing == id
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (on) c.crimsonWash else Color.Transparent), verticalAlignment = Alignment.CenterVertically) {
        if (s.waiting == id) Box(Modifier.size(48.dp).clickable { a.playRow(r.path) }.semantics { contentDescription = "Berhenti" }, contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(18.dp), color = c.crimson, strokeWidth = 2.dp) }
        else IconBtn(if (on) "square" else "play", (if (on) "Hentikan " else "Putar ") + r.title, tint = if (on) c.crimson else c.ink) { a.playRow(r.path) }
        Row(Modifier.weight(1f).clickable { a.open(r.path) }.heightIn(min = 52.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Txt(r.title, size = 14.sp, maxLines = 2)
                val len = m?.seconds ?: s.lengths[r.path]
                Txt(r.file + if (len != null) " · " + SoundPanel.time(len) else "", size = 11.sp, muted = true, mono = true, maxLines = 1)
            }
            if (m != null) Text("diganti", Modifier.padding(horizontal = 4.dp).clip(RoundedCornerShape(6.dp)).border(1.dp, c.ok, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp), color = c.ok, fontSize = 11.sp)
            Ico("chevron-right", Modifier.size(16.dp), c.muted)
        }
    }
}

// ------------------------------------------------------------------------------------------------ one sound
/** a play button: the same one stops */
@Composable
private fun Play(id: String, text: String, s: SoundUi, quiet: Boolean = true, onClick: () -> Unit) {
    val icon = if (s.playing == id) "square" else if (s.waiting == id) "loader-circle" else "play"
    if (quiet) Quiet(text, icon, onClick = onClick) else Ghost(text, icon, onClick = onClick)
}

@Composable
private fun SoundEditor(s: SoundUi, o: SoundOpenUi, a: SoundActions) {
    val c = LocalStudio.current; val m = s.mods[o.path]; val src = s.src; val p = s.p
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Ghost("Daftar suara", "chevron-left") { a.close() }
        Column { Txt(o.title, size = 17.sp, bold = true); Txt(o.about, size = 12.sp, muted = true) }
        if (o.unused) Txt("Tidak ada bagian game yang kami temukan memakai suara ini, jadi penggantinya mungkin tidak pernah terdengar.", size = 13.sp, color = c.warn)
        if (!o.ready) return@Column
        // while editing, the original's button is next to the result's
        if (src == null || m != null) Buttons {
            if (src == null) Play("orig", "Dengar aslinya", s) { a.playOriginal() }
            if (m != null) { Play("mod", "Dengar di mod", s) { a.playMod() }; Ghost("Kembalikan asli", "rotate-ccw", enabled = s.progress == null) { a.revert() } }
        }
        if (m != null) Txt("Di mod: ${m.note.ifEmpty { "suara baru" }} · ${SoundPanel.size(m.size)}", size = 12.sp, muted = true)
        HorizontalDivider(color = c.line)
        Txt("Suara baru", size = 15.sp, bold = true)
        if (src == null || p == null) Pick(s, o, a) else Work(s, o, src, p, a)
    }
}

@Composable
private fun Pick(s: SoundUi, o: SoundOpenUi, a: SoundActions) {
    val c = LocalStudio.current
    Buttons {
        Quiet("Pilih file", "upload", enabled = !s.reading && !s.recording) { a.pickFile() }
        if (s.recording) Primary("Selesai", "square", small = true) { a.record() } else Quiet("Rekam", "mic", enabled = !s.reading) { a.record() }
    }
    Txt("MP3, OGG, WAV, M4A, atau FLAC", size = 12.sp, muted = true)
    if (s.pick.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
        if (s.reading) { CircularProgressIndicator(Modifier.size(14.dp), color = c.crimson, strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
        Txt(s.pick, size = 13.sp, color = if (s.pickErr) c.crimson else c.ink)
    }
    if (s.micSettings) Quiet("Buka setelan izin", "settings-2") { a.openSettings() }
    Txt(o.rule, size = 12.sp, muted = true)
    Txt("Pakai suara dan lagu buatanmu sendiri, atau yang sudah diizinkan pemiliknya. Lagu dan suara orang lain tanpa izin tidak diterima di Mod Library.", size = 12.sp, muted = true)
}

/** the number that is being typed: a button counts it first (a tap on a button leaves the keyboard where it is) */
private class Draft { var commit: (() -> Unit)? = null }

@Composable
private fun Work(s: SoundUi, o: SoundOpenUi, src: SoundSrcUi, p: SoundParams, a: SoundActions) {
    val c = LocalStudio.current; val w = src.work; val busy = s.progress != null
    val draft = remember { Draft() }; val focus = LocalFocusManager.current
    fun act(f: (SoundParams) -> Unit) { draft.commit?.invoke(); focus.clearFocus(); f(s.p ?: p) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Txt(w.name, size = 13.sp, bold = true, maxLines = 1); Txt(SoundPanel.time(w.samples.toDouble() / w.rate), size = 12.sp, muted = true) }
        Ghost("Ganti file", enabled = !busy) { a.other() }
    }
    Wave(s, src, p, a)
    Buttons {
        Play("result", "Dengar hasil", s) { act { a.playResult() } }
        Play("orig", "Aslinya", s, quiet = false) { a.playOriginal() }
        if (w.hasSeam(p)) Play("seam", "Sambungan ulang", s, quiet = false) { act { a.playSeam() } }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Seconds("Mulai (detik)", p.start, w, draft, Modifier.weight(1f)) { a.set(w.start(s.p ?: p, it)) }
        Seconds("Akhir (detik)", p.end, w, draft, Modifier.weight(1f)) { a.set(w.end(s.p ?: p, it)) }
    }
    Ghost("Buang hening", "scissors") { act { a.set(w.trim(it)) } }
    Column {
        Row { Txt("Volume", Modifier.weight(1f), size = 13.sp); Txt((if (p.gain > 0) "+" else "") + idFixed(p.gain, 1) + " dB", size = 13.sp, mono = true, muted = true) }
        Slider(p.gain.toFloat(), { v -> val g = (v * 2).roundToInt() / 2.0; if (g != p.gain) act { a.set(it.copy(gain = g)) } }, valueRange = -24f..24f, modifier = Modifier.heightIn(max = 48.dp).semantics { contentDescription = "Volume" },
            colors = SliderDefaults.colors(thumbColor = c.crimson, activeTrackColor = c.crimson, inactiveTrackColor = c.line))
        Ghost("Samakan volume dengan aslinya", "volume-2") { act { a.match() } }
    }
    if (o.music) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, c.line, RoundedCornerShape(10.dp)).padding(horizontal = 6.dp, vertical = 4.dp)) {
        Check("Lagu berulang terus", w.loops(p), enabled = !p.same, tip = "Lagu diputar dari Mulai sampai Akhir, lalu lompat ke titik Ulang dari dan main lagi sampai Akhir, terus begitu. Tekan Sambungan ulang untuk mendengar lompatannya.") { on -> act { a.set(it.copy(loopOn = on)) } }
        if (w.hasFrom(p)) {
            Seconds("Ulang dari (detik)", p.from, w, draft, Modifier.padding(horizontal = 6.dp).width(150.dp)) { a.set(w.from(s.p ?: p, it)) }
            Check("Haluskan sambungan ulang", p.smooth) { on -> act { a.set(it.copy(smooth = on)) } }
        }
        Check("Panjang dan titik ulang sama dengan lagu asli", p.same) { on -> act { a.set(it.copy(same = on)) } }
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt("Supaya bisa dipakai bareng mod musik lain", Modifier.weight(1f, fill = false), size = 12.sp, muted = true)
            Tip("Dua mod yang masing-masing mengubah panjang lagu tidak bisa dipakai bersamaan: daftar lagunya saling menimpa. Dengan panjang yang sama, mod ini aman dipakai bareng mod musik lain.")
        }
    }
    for (h in s.hints) Txt(h.text, size = 13.sp, color = if (h.warn) c.warn else c.ink)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Primary("Pakai di mod", "check", enabled = !busy) { act { a.apply() } }
        Txt("± ${SoundPanel.size(w.bytes(p))} di mod", size = 12.sp, muted = true)
    }
    s.progress?.let { v ->
        LinearProgressIndicator({ v }, Modifier.fillMaxWidth(), color = c.crimson, trackColor = c.line, drawStopIndicator = {})
        Row(verticalAlignment = Alignment.CenterVertically) { Txt("Menyimpan suara…", Modifier.weight(1f), size = 13.sp); Ghost("Batal") { a.cancel() } }
    }
}

/** a field of seconds: the number counts when the keyboard is done or the field is left */
@Composable
private fun Seconds(label: String, value: Int, w: SoundWork, draft: Draft, modifier: Modifier = Modifier, onSet: (Int) -> Unit) {
    val c = LocalStudio.current; val focus = LocalFocusManager.current
    var text by remember(value) { mutableStateOf(w.field(value)) }
    var had by remember { mutableStateOf(false) }
    fun commit() {
        val v = SoundPanel.number(text)
        if (text != w.field(value)) { text = w.field(value); if (v != null) onSet(w.samplesOf(v)) }
    }
    val last by rememberUpdatedState(::commit)
    Column(modifier) {
        Txt(label, size = 13.sp, muted = true)
        BasicTextField(text, { text = it }, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink, fontSize = 15.sp), cursorBrush = SolidColor(c.crimson),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) draft.commit = { last() } else if (had) commit(); had = it.isFocused }.semantics { contentDescription = label }
                .clip(RoundedCornerShape(8.dp)).border(1.dp, c.line, RoundedCornerShape(8.dp)).background(c.paper).heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 13.dp))
    }
}

// ------------------------------------------------------------------------------------------------ the drawing
/** the new sound with the original behind it, and the marks: they can be dragged; a tap elsewhere plays from there */
@Composable
private fun Wave(s: SoundUi, src: SoundSrcUi, p: SoundParams, a: SoundActions) {
    val c = LocalStudio.current; val w = src.work; val n = w.samples.toFloat(); val now by rememberUpdatedState(p); val orig = s.orig
    Box(Modifier.fillMaxWidth().height(112.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, c.line, RoundedCornerShape(8.dp)).background(c.paper)
        .semantics { contentDescription = "Gambar suara baru dengan titik mulai dan akhir" }
        .pointerInput(src) {
            val near = 28.dp.toPx(); val slop = viewConfiguration.touchSlop; val pad = PAD.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(); val x0 = down.position.x; val p0 = now; val low = down.position.y > size.height / 2
                fun at(x: Float) = ((x - pad) / (size.width - 2 * pad) * n).roundToInt().coerceIn(0, w.samples)
                // the mark that is nearest; where two lie on each other, the half of the drawing decides
                val marks = listOf("start" to p0.start, "end" to p0.end) + if (w.hasFrom(p0)) listOf("from" to p0.from) else emptyList()
                val (on, far) = marks.map { (k, v) -> k to abs(pad + v / n * (size.width - 2 * pad) - x0) + (if ((k == "from") == low) 0f else 6.dp.toPx()) }.minBy { it.second }
                if (far >= near) { waitForUpOrCancellation()?.let { it.consume(); a.playFrom(at(x0)) }; return@awaitEachGesture }
                var moved = false
                while (true) {
                    val e = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!e.pressed || e.isConsumed) break
                    val dx = abs(e.position.x - x0)
                    if (!moved && abs(e.position.y - down.position.y) > maxOf(dx, slop)) break           // the panel is scrolled
                    if (!moved && dx < slop / 2) continue
                    moved = true; e.consume()
                    val v = at(e.position.x); val q = now
                    a.set(when (on) { "start" -> w.start(q, v); "end" -> w.end(q, v); else -> w.from(q, v) })
                }
            }
        }) {
        Canvas(Modifier.fillMaxSize()) {
            val pad = PAD.toPx(); val wide = size.width - 2 * pad; val x = { v: Int -> pad + v / n * wide }; val gain = 10.0.pow(p.gain / 20).toFloat()
            if (w.fixed(p) && orig != null) bars(orig, x(p.start), w.info.samples / n * wide, 1f, c.muted.copy(alpha = 0.35f))
            bars(src.peaks, pad, wide, gain, c.crimson.copy(alpha = 0.85f))
            val veil = c.surface2.copy(alpha = 0.78f); val last = x(w.last(p))
            drawRect(veil, Offset.Zero, Size(x(p.start), size.height)); drawRect(veil, Offset(last, 0f), Size(size.width - last, size.height))
            drawLine(c.line, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx())
            mark(x(p.start), c.ink, true); mark(x(p.end), c.ink, true)
            if (w.hasFrom(p)) mark(x(p.from), c.gold, false)
        }
        if (s.playing == "result" || s.playing == "seam") {
            var place by remember { mutableStateOf(-1) }
            LaunchedEffect(s.playing) { while (true) withFrameNanos { place = a.place() } }
            Canvas(Modifier.fillMaxSize()) { if (place >= 0) { val q = PAD.toPx() + (p.start + place) / n * (size.width - 2 * PAD.toPx()); drawRect(c.ink, Offset(q - 0.75.dp.toPx(), 0f), Size(1.5.dp.toPx(), size.height)) } }
        }
    }
}
/** room at both ends of the drawing, so that a mark on the very start or end can be seen and grabbed */
private val PAD = 9.dp
private fun DrawScope.bars(k: FloatArray, from: Float, wide: Float, scale: Float, color: Color) {
    val n = k.size / 2; val w = wide / n; val mid = size.height / 2; val amp = mid - 12.dp.toPx()
    for (i in 0 until n) {
        val hi = minOf(1f, k[i * 2 + 1] * scale); val lo = maxOf(-1f, k[i * 2] * scale); val x = from + i * w
        if (x > size.width) break
        drawRect(color, Offset(x, mid - hi * amp), Size(maxOf(0.6f, w), maxOf(1f, (hi - lo) * amp)))
    }
}
private fun DrawScope.mark(x: Float, color: Color, top: Boolean) {
    val q = x.coerceIn(1.dp.toPx(), size.width - 1.dp.toPx()); val y = if (top) 0f else size.height; val d = if (top) 1 else -1; val r = 8.dp.toPx()
    drawRect(color, Offset(q - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
    drawPath(Path().apply { moveTo(q - r, y); lineTo(q + r, y); lineTo(q, y + d * 13.dp.toPx()); close() }, color)
}
