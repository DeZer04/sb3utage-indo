// The "Efek" tab of Karakter (effects.js): every effect of a character with its picture and the motions that use it, one
// colour for all of them, or one effect alone: colour, size, single layers, switched off, another effect in its place.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.github.dezer04.sb3umodstudio.core.FxEdit
import io.github.dezer04.sb3umodstudio.core.studio.Effects
import io.github.dezer04.sb3umodstudio.core.studio.FxForm
import kotlin.math.roundToInt

private val PRESETS = listOf(0xff3b30, 0xff8a1f, 0xffd21f, 0x35d06a, 0x2bd4ff, 0x3a7bff, 0xa04bff, 0xff4fb0)
private val NIGHT = Color(0xFF101218)
private fun rgb(c: Int) = Color(0xFF000000 or (c.toLong() and 0xFFFFFF))

@Composable
fun EfekPanel(s: FxUi, a: FxActions) {
    val open = s.open
    if (open == null) FxList(s, a) else FxEditor(s, open, a)
}

// ------------------------------------------------------------------------------------------------ the list
@Composable
private fun FxList(s: FxUi, a: FxActions) {
    val cards = s.cards
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), s.list, PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item("#kepala", { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt("Semua efek satu karakter: tebasan, api, cahaya, debu. Gambarnya perkiraan dari depan; gerakan aslinya terlihat di game.", size = 13.sp, muted = true)
                if (s.chars.isNotEmpty()) Select("Karakter", (if (s.pl == null) listOf("" to "Pilih karakter…") else emptyList()) + s.chars, s.pl ?: "") { if (it.isNotEmpty()) a.setChar(it) }
                if (!cards.isNullOrEmpty()) {
                    Colours(s.form, a)
                    Buttons {
                        Primary("Pakai untuk semua efek", "palette", small = true) { a.applyAll() }
                        if (!s.form.op.neutral) Ghost("Reset", "rotate-ccw") { a.resetForm() }
                    }
                    HorizontalDivider(color = LocalStudio.current.line)
                    Row(verticalAlignment = Alignment.Bottom) { Txt(s.count, Modifier.weight(1f), size = 13.sp, bold = true); Txt("Ketuk untuk mengubah satu efek", size = 12.sp, muted = true) }
                } else Txt(if (cards == null) "Membaca efek…" else s.empty, size = 13.sp, muted = true)
            }
        }
        items(cards ?: emptyList(), key = { it.slot }, contentType = { "efek" }) { Card(it, s, a) }
    }
}

@Composable
private fun Card(e: FxCardUi, s: FxUi, a: FxActions) {
    val c = LocalStudio.current; val pic = s.pics[e.slot]
    DisposableEffect(e.slot) { a.need(e.slot); onDispose { a.drop(e.slot) } }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, c.line, RoundedCornerShape(12.dp)).background(c.paper).clickable { a.open(e.slot) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(4f / 3).background(NIGHT)) {
            if (pic != null) Image(pic.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (e.off) Text("dimatikan", Modifier.align(Alignment.Center), color = c.onStageMuted, fontSize = 12.sp)
            Row(Modifier.align(Alignment.BottomStart).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) { for (d in pic?.dots ?: emptyList()) Box(Modifier.size(11.dp).clip(CircleShape).background(rgb(d)).border(1.dp, Color(0x66FFFFFF), CircleShape)) }
        }
        Column(Modifier.padding(horizontal = 9.dp, vertical = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(e.name, Modifier.weight(1f), size = 14.sp, bold = true, maxLines = 1)
                if (e.changed) Chip("diubah", c.ok)
            }
            Txt(e.uses, size = 11.sp, muted = true, maxLines = 3)
        }
    }
}
@Composable
private fun Chip(text: String, tint: Color, onClick: (() -> Unit)? = null) = Text(text, Modifier.clip(RoundedCornerShape(6.dp)).border(1.dp, tint, RoundedCornerShape(6.dp))
    .then(if (onClick != null) Modifier.clickable { onClick() }.heightIn(min = 32.dp).padding(horizontal = 9.dp, vertical = 7.dp) else Modifier.padding(horizontal = 6.dp, vertical = 2.dp)), color = tint, fontSize = if (onClick != null) 12.sp else 11.sp)

// ------------------------------------------------------------------------------------------------ the colour controls
@Composable
private fun Colours(f: FxForm, a: FxActions) {
    val c = LocalStudio.current; var more by remember { mutableStateOf(f.sat != 100 || f.light != 100 || f.alpha != 100) }; var picker by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("Warna", bold = true, size = 15.sp)
            Tip("Geser warna memutar semua warna sama jauh (merah jadi biru, kuning jadi hijau). Satu warna memberi semua lapisan rona yang sama; terang-gelapnya tetap. Putih dan abu-abu tidak berubah kecuali dicentang.")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Seg("Geser warna", f.mode == "hue", Modifier.weight(1f)) { a.setForm(f.copy(mode = "hue")) }
            Seg("Satu warna", f.mode == "tint", Modifier.weight(1f)) { a.setForm(f.copy(mode = "tint")) }
        }
        if (f.mode == "hue") Column {
            Row { Txt("Geser", Modifier.weight(1f), size = 13.sp); Txt("${if (f.hue > 0) "+" else ""}${f.hue}°", size = 13.sp, mono = true, muted = true) }
            // the strip shows what red becomes at each place
            Strip("Geser warna", (f.hue + 180) / 360f, remember { Brush.horizontalGradient((0..12).map { Color.hsv((it * 30f + 180) % 360, 0.85f, 1f) }) }) { v ->
                val h = ((v * 360 - 180) / 5).roundToInt() * 5; a.setForm(f.copy(hue = if (h in -7..7) 0 else h)) }
        } else {
            // one row on the narrowest phone too
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { for (p in PRESETS) Swatch(p, "Warna ${FxForm.hex(p)}", f.tint == p, Modifier.weight(1f).height(42.dp)) { a.setForm(f.copy(tint = p)) } }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (f.tint !in PRESETS) Swatch(f.tint, "Warna ${FxForm.hex(f.tint)}", true) { picker = true }
                Quiet("Warna lain", "palette") { picker = true }
                Check("Bagian putih ikut", f.white) { a.setForm(f.copy(white = it)) }
            }
        }
        Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { more = !more }.heightIn(min = 40.dp).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico(if (more) "chevron-down" else "chevron-right", Modifier.size(16.dp), c.muted); Txt("  Jenuh, terang, pekat", size = 13.sp, muted = true)
            if (!more && (f.sat != 100 || f.light != 100 || f.alpha != 100)) Txt("  ${f.sat}% · ${f.light}% · ${f.alpha}%", size = 12.sp, mono = true, muted = true)
        }
        if (more) {
            fun ten(v: Int) = (v / 10f).roundToInt() * 10
            SliderRow("Jenuh", f.sat, 0..300, "${f.sat}%") { a.setForm(f.copy(sat = ten(it))) }
            SliderRow("Terang", f.light, 10..300, "${f.light}%") { a.setForm(f.copy(light = maxOf(10, ten(it)))) }
            SliderRow("Pekat", f.alpha, 0..300, "${f.alpha}%") { a.setForm(f.copy(alpha = ten(it))) }
        }
    }
    if (picker) ColourDialog(f.tint, { picker = false }) { picker = false; a.setForm(f.copy(tint = it)) }
}
@Composable
internal fun Swatch(color: Int, label: String, on: Boolean, modifier: Modifier = Modifier.size(42.dp), onClick: () -> Unit) {
    val c = LocalStudio.current
    Box(modifier.clip(RoundedCornerShape(10.dp)).border(if (on) 2.dp else 1.dp, if (on) c.ink else c.line, RoundedCornerShape(10.dp)).selectable(on) { onClick() }.semantics { contentDescription = label }.padding(if (on) 4.dp else 1.dp)
        .clip(RoundedCornerShape(if (on) 7.dp else 9.dp)).background(rgb(color)))
}

/** a strip of colours with a mark one drags; at: 0..1 */
@Composable
private fun Strip(label: String, at: Float, brush: Brush, onChange: (Float) -> Unit) {
    val now by rememberUpdatedState(onChange)
    Canvas(Modifier.fillMaxWidth().height(44.dp).semantics {
        contentDescription = label; progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..1f); setProgress { now(it.coerceIn(0f, 1f)); true }
    }.pointerInput(Unit) {
        awaitEachGesture {
            val d = awaitFirstDown(); val r = 11.dp.toPx()
            fun go(x: Float) = now(((x - r) / (size.width - 2 * r)).coerceIn(0f, 1f))
            // a finger that goes up or down scrolls the page and leaves the colour alone
            val drag = awaitHorizontalTouchSlopOrCancellation(d.id) { p, _ -> p.consume(); go(p.position.x) }
            if (drag != null) horizontalDrag(drag.id) { it.consume(); go(it.position.x) }
            else if (currentEvent.changes.any { it.id == d.id && !it.pressed && !it.isConsumed }) go(d.position.x)
        }
    }) {
        val r = 11.dp.toPx(); val h = 18.dp.toPx(); val x = r + at.coerceIn(0f, 1f) * (size.width - 2 * r)
        drawRoundRect(brush, Offset(0f, (size.height - h) / 2), size.copy(height = h), CornerRadius(h / 2))
        drawCircle(Color.White, r, Offset(x, size.height / 2)); drawCircle(Color(0xFF2A2D38), r, Offset(x, size.height / 2), style = Stroke(2.dp.toPx()))
    }
}

/** any colour: hue, strength, brightness, or its number */
@Composable
internal fun ColourDialog(start: Int, onClose: () -> Unit, onPick: (Int) -> Unit) = Dialog(onClose) { ColourPicker(start, onClose, onPick) }
@Composable
fun ColourPicker(start: Int, onClose: () -> Unit, onPick: (Int) -> Unit) {
    val c = LocalStudio.current
    val hsl = remember { FxEdit.rgb2hsl((start shr 16) and 255, (start shr 8) and 255, start and 255) }
    var h by remember { mutableStateOf(hsl[0].toFloat()) }; var sat by remember { mutableStateOf(hsl[1].toFloat()) }; var l by remember { mutableStateOf(hsl[2].toFloat()) }
    var typed by remember { mutableStateOf(FxForm.hex(start)) }; var exact by remember { mutableStateOf<Int?>(start) }
    fun of(h: Float, s: Float, l: Float) = FxEdit.hsl2rgb(h.toDouble(), s.toDouble(), l.toDouble()).let { (it[0] shl 16) or (it[1] shl 8) or it[2] }
    val now = exact ?: of(h, sat, l)
    fun moved() { exact = null; typed = FxForm.hex(of(h, sat, l)) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.paper).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(rgb(now)).border(1.dp, c.line, RoundedCornerShape(12.dp)))
            Field("Kode warna", typed, "#3a7bff", modifier = Modifier.weight(1f)) { t ->
                typed = t; val v = t.trim().removePrefix("#")
                if (v.length == 6) v.toIntOrNull(16)?.let { n -> exact = n; FxEdit.rgb2hsl((n shr 16) and 255, (n shr 8) and 255, n and 255).let { h = it[0].toFloat(); sat = it[1].toFloat(); l = it[2].toFloat() } }
            }
        }
        Txt("Warna", size = 13.sp, muted = true)
        Strip("Warna", h / 360, remember { Brush.horizontalGradient((0..12).map { Color.hsv(it * 30f % 360, 1f, 1f) }) }) { h = minOf(359.9f, it * 360); moved() }
        Txt("Kuat warnanya", size = 13.sp, muted = true)
        Strip("Kuat warnanya", sat, Brush.horizontalGradient(listOf(rgb(of(h, 0f, l)), rgb(of(h, 1f, l))))) { sat = it; moved() }
        Txt("Gelap ke terang", size = 13.sp, muted = true)
        Strip("Gelap ke terang", l, Brush.horizontalGradient(listOf(Color.Black, rgb(of(h, sat, 0.5f)), Color.White))) { l = it; moved() }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { Ghost("Batal") { onClose() }; Primary("Pakai warna", "check", small = true) { onPick(now) } }
    }
}

// ------------------------------------------------------------------------------------------------ one effect
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FxEditor(s: FxUi, e: FxOpenUi, a: FxActions) {
    val c = LocalStudio.current; val swap = s.swap
    Column(Modifier.fillMaxSize()) {
        Ghost("Daftar efek", "chevron-left", modifier = Modifier.padding(start = 12.dp)) { a.close() }
        // the picture stays in sight while the controls under it are scrolled
        Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(max = 230.dp).aspectRatio(624f / 360, matchHeightConstraintsFirst = false).clip(RoundedCornerShape(12.dp)).background(NIGHT)) {
            s.big?.let { Image(it, "Pratinjau ${e.name}", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            if (s.big != null && s.bigEmpty) Text(if (e.off && swap == null) "Efek ini mati (tidak digambar)" else "Tidak ada yang digambar", Modifier.align(Alignment.Center), color = c.onStageMuted, fontSize = 14.sp)
            if (swap != null && swap.about.isNotEmpty()) Text(if (swap.slot >= 0) "Pengganti: ${swap.about}" else swap.about, Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xCC000000)).padding(horizontal = 8.dp, vertical = 3.dp), color = c.highlight, fontSize = 12.sp)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Txt(e.name, size = 17.sp, bold = true); if (e.changed) Chip("diubah", c.ok) }
                Txt(e.uses, size = 12.sp, muted = true)
            }
            if (e.groups.isNotEmpty() && swap == null) Select("Lihat kelompok", listOf(0L to "Semua (${e.groups.size})") + e.groups, s.group) { a.setGroup(it) }
            Colours(s.form, a)
            Buttons {
                Primary("Pakai warna ini", "check", small = true, enabled = swap == null) { a.apply() }
                if (!s.form.op.neutral) Ghost("Reset", "rotate-ccw") { a.resetForm() }
            }
            HorizontalDivider(color = c.line)
            Buttons {
                Quiet(if (e.off) "Nyalakan lagi" else "Matikan efek", if (e.off) "wand-sparkles" else "x") { a.turn(e.off) }
                if (e.changed) Quiet("Kembalikan asli", "rotate-ccw") { a.restore() }
            }
            Size(e, a)
            FoldLine("Per lapisan (${e.layers.size})", null, {}) {
                Txt("Satu lapisan bisa diberi warna sendiri atau disembunyikan. Ketuk kotak warnanya.", size = 12.sp, muted = true)
                for (l in e.layers) Layer(l, a)
            }
            FoldLine("Ganti dengan efek lain", swap != null, { a.openSwap(it) }) { if (swap != null) Swap(s, e, swap, a) }
            if (e.textures.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Txt("Gambar milik karakter ini (warnanya diubah di Tekstur):", size = 12.sp, muted = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { for (t in e.textures) Chip(t, c.crimson) { a.texture(t) } }
            }
        }
    }
}

@Composable
private fun Size(e: FxOpenUi, a: FxActions) {
    val note = Effects.sizeNote(e.reach)
    if (e.size == null) { Txt("Ukuran efek ini diatur kode game, jadi tidak bisa diubah di sini.", size = 12.sp, muted = true); return }
    if (e.reach != "none") {
        var v by remember(e) { mutableStateOf(e.size.toDouble()) }
        Stepper("Ukuran", v, 10.0, "%", 10.0) { v = minOf(500.0, it) }
        if (!e.sameSize) Txt("Ukurannya beda-beda di tiap gerak. Angka ini milik yang pertama; yang lain ikut sebanding.", size = 12.sp, muted = true)
        if (v.roundToInt() != e.size) Quiet("Ubah ukuran", "check") { a.resize(v.roundToInt()) }
    }
    if (note.isNotEmpty()) Txt(note, size = 12.sp, muted = true)
}

@Composable
private fun Layer(l: FxLayerUi, a: FxActions) {
    var picker by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Swatch(l.color, "Warna lapisan ${l.i + 1}", false) { picker = true }
        Column(Modifier.weight(1f)) { Txt(l.name, size = 14.sp, maxLines = 1); Txt(l.what, size = 11.sp, muted = true, maxLines = 1) }
        Check("tampil", l.on) { a.showLayer(l.i, it) }
    }
    if (picker) ColourDialog(l.color, { picker = false }) { picker = false; if (it != l.color) a.layerColour(l.i, it) }
}

@Composable
private fun Swap(s: FxUi, e: FxOpenUi, w: FxSwapUi, a: FxActions) {
    Select("Karakter", s.chars.map { (pl, n) -> pl to if (pl == s.pl) "$n (karakter ini)" else n }, w.char) { a.swapChar(it) }
    if (w.effects.isNotEmpty()) Select("Efek", w.effects, w.slot) { a.swapEffect(it) }
    if (w.groups.isNotEmpty()) Select("Kelompok", listOf(0L to "Semua, sesuai nomornya") + w.groups, w.pick) { a.swapGroup(it) }
    Txt("Efek penggantinya muncul setiap kali ${e.name} dipanggil. Warna di atas ikut dipakai.", size = 12.sp, muted = true)
    Primary("Ganti", "check", small = true, enabled = w.slot >= 0) { a.swap() }
}

/** <details>; open: null = it opens and closes by itself */
@Composable
internal fun FoldLine(title: String, open: Boolean?, onToggle: (Boolean) -> Unit, content: @Composable () -> Unit) {
    val c = LocalStudio.current; var own by remember { mutableStateOf(foldsOpen) }; val on = open ?: own
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { own = !on; onToggle(!on) }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico(if (on) "chevron-down" else "chevron-right", Modifier.size(16.dp), c.muted); Txt("  $title", size = 14.sp, bold = true)
        }
        if (on) Column(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}
