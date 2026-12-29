// Buat Karakter (beta): a new character from one of the game's generals, in eight steps, the page of charwiz.js on a phone:
// the steps in a row that scrolls, the model over the form, "Kembali" and "Lanjut" under it. The sentences are the web's.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dezer04.sb3umodstudio.core.CharCore
import io.github.dezer04.sb3umodstudio.core.CharFx
import io.github.dezer04.sb3umodstudio.core.CharNote
import io.github.dezer04.sb3umodstudio.core.Draft
import io.github.dezer04.sb3umodstudio.core.Expert
import io.github.dezer04.sb3umodstudio.core.FxTone
import io.github.dezer04.sb3umodstudio.core.Moves
import io.github.dezer04.sb3umodstudio.core.PartColour
import io.github.dezer04.sb3umodstudio.core.Roster
import io.github.dezer04.sb3umodstudio.maker.MakerArt
import io.github.dezer04.sb3umodstudio.maker.Pembuat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val FX_NAMES = mapOf("square" to "Serangan biasa", "skill" to "Jurus", "ougi" to "Serangan khusus", "basara" to "Serangan Basara")
private val STRENGTHS = listOf("health" to "Kesehatan", "attack" to "Serangan", "defense" to "Pertahanan")
private fun skillName(k: String) = "Jurus ${Moves.BUTTONS.getValue(k).name}"

@Composable
fun MakerScreen(s: MakerUi, a: MakerActions) {
    val d = s.d
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt("Buat Karakter", bold = true, size = 20.sp); BetaTag()
            Box(Modifier.weight(1f))
            if (d != null) Ghost("Semua karakterku", "arrow-left") { a.home() }
        }
        if (d == null) Home(s, a) else Work(s, a, d)
    }
}

@Composable
private fun BetaTag() {
    val c = LocalStudio.current
    Box(Modifier.padding(start = 6.dp).clip(RoundedCornerShape(5.dp)).background(c.crimsonWash).padding(horizontal = 5.dp, vertical = 1.dp)) {
        Text("Beta", color = c.crimson, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, lineHeight = 14.sp)
    }
}

// ------------------------------------------------------------------------------------------------ the characters so far
@Composable
private fun Home(s: MakerUi, a: MakerActions) {
    val c = LocalStudio.current; val time = remember { SimpleDateFormat("d MMM yyyy, HH.mm", Locale("id", "ID")) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Txt("Buat karakter baru dari karakter yang sudah ada di game. Gerakannya sama. Nama, warna, gambar, dan kekuatannya pilihanmu.")
        for (e in s.list.orEmpty()) key(e.key) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, c.line, RoundedCornerShape(10.dp)).background(c.paper).padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt(e.name.ifEmpty { "Belum bernama" }, bold = true, maxLines = 1)
                    Txt("dari ${Roster.BASES[e.base].name}" + if (e.saved > 0) " · ${time.format(Date(e.saved))}" else "", size = 12.sp, muted = true)
                }
                Quiet("Lanjutkan") { a.open(e.key) }
                IconBtn("trash-2", "Hapus ${e.name.ifEmpty { "karakter ini" }}") { a.delete(e) }
            }
        }
        Primary("Buat karakter baru", "user-plus", enabled = s.list != null) { a.create() }
    }
}

// ------------------------------------------------------------------------------------------------ one character
/** nothing on the stage changes in these; the form gets the room (a keyboard may take half of it) */
private val TYPING = setOf("name", "strength")

@Composable
private fun Work(s: MakerUi, a: MakerActions, d: Draft) {
    val c = LocalStudio.current; val at = Pembuat.STEPS.indexOfFirst { it.first == d.step }.coerceAtLeast(0)
    Column(Modifier.fillMaxSize()) {
        val row = rememberLazyListState(maxOf(0, at - 1))
        LaunchedEffect(at) { row.animateScrollToItem(maxOf(0, at - 1)) }
        LazyRow(Modifier.fillMaxWidth(), row, PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(Pembuat.STEPS) { i, (k, name) ->
                val on = i == at
                Column(Modifier.widthIn(min = 92.dp, max = 150.dp).clip(RoundedCornerShape(8.dp)).background(if (on) c.crimsonWash else c.paper).border(1.dp, if (on) c.crimson else c.line, RoundedCornerShape(8.dp))
                    .selectable(on, role = Role.Tab) { a.step(k) }.heightIn(min = 50.dp).padding(horizontal = 8.dp, vertical = 5.dp)) {
                    Text("${i + 1}. $name", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (on) c.crimson else if (i < at) c.ok else c.ink, maxLines = 1, softWrap = false, lineHeight = 16.sp)
                    Text(s.sums[k] ?: "-", fontSize = 11.sp, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 14.sp)
                }
            }
        }
        // the 3D view stays attached when the form has the room (1 dp high): its GL context and model survive
        val full = d.step in TYPING
        Box(Modifier.padding(top = 8.dp).then(if (full) Modifier.height(1.dp) else Modifier.weight(if (d.step == "check") 0.4f else 0.75f)).fillMaxWidth().background(Brush.radialGradient(listOf(c.stage2, c.stage)))) {
            LocalViewer.current?.invoke(Modifier.fillMaxSize())
            s.stage?.let { Text(it, Modifier.align(Alignment.Center).padding(24.dp), color = c.onStageMuted, fontSize = 14.sp) }
        }
        key(d.step) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { StepForm(s, a, d) }
        }
        HorizontalDivider(color = c.line)
        Row(Modifier.fillMaxWidth().background(c.paper).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Ghost("Kembali", "arrow-left", enabled = at > 0) { a.next(-1) }
            Box(Modifier.weight(1f))
            if (at < Pembuat.STEPS.size - 1) Primary("Lanjut", "arrow-right", small = true) { a.next(1) }
        }
    }
}

/** one step's form (also drawn alone by the screenshot tests) */
@Composable
fun StepForm(s: MakerUi, a: MakerActions, d: Draft) = when (d.step) {
    "name" -> NameStep(a, d)
    "colour" -> LookStep(s, a, d)
    "weapon" -> WeaponStep(s, a, d)
    "picture" -> PictureStep(s, a, d)
    "strength" -> StrengthStep(s, a, d)
    "moves" -> MovesStep(s, a, d)
    "check" -> SaveStep(s, a)
    else -> BaseStep(s, a, d)
}

@Composable
private fun Head(t: String) = Txt(t, bold = true, size = 18.sp)
@Composable
private fun Radio(label: String, on: Boolean, modifier: Modifier = Modifier, onPick: () -> Unit) {
    val c = LocalStudio.current
    Row(modifier.clip(RoundedCornerShape(6.dp)).selectable(on, role = Role.RadioButton) { onPick() }.heightIn(min = 44.dp).padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(on, null, Modifier.padding(horizontal = 10.dp), colors = RadioButtonDefaults.colors(selectedColor = c.crimson, unselectedColor = c.muted)); Txt(label)
    }
}
/** 'Gelap / terang': steps of 0.1 */
@Composable
private fun Light(label: String, v: Double, from: Double, to: Double, onChange: (Double) -> Unit) =
    SliderRow(label, (v * 10).roundToInt().coerceIn((from * 10).roundToInt(), (to * 10).roundToInt()), (from * 10).roundToInt()..(to * 10).roundToInt(), String.format(Locale("id", "ID"), "%.1f", v)) { onChange(it / 10.0) }

/** the colour and light of a choice; touching either switches it on */
@Composable
private fun ToneRow(name: String, t: ToneUi, from: Double, to: Double, onChange: (ToneUi) -> Unit) {
    var pick by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Swatch(MakerArt.rgb(t.hue, t.sat), "Warna $name", false, Modifier.size(56.dp, 46.dp)) { pick = true }
        Box(Modifier.weight(1f)) { Light("Gelap / terang", t.light, from, to) { onChange(t.copy(light = it, on = true)) } }
    }
    if (pick) ColourDialog(MakerArt.rgb(t.hue, t.sat), { pick = false }) { rgb -> pick = false; val (h, sat) = MakerArt.hueSat(rgb); onChange(t.copy(hue = h, sat = sat, on = true)) }
}
/** a box with a switch, a colour and a light slider */
@Composable
private fun ColourBox(name: String, t: ToneUi, from: Double = 0.4, to: Double = 5.0, onChange: (ToneUi) -> Unit) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, if (t.on) c.crimson else c.line, RoundedCornerShape(12.dp)).background(c.paper).padding(start = 2.dp, end = 12.dp, bottom = 8.dp)) {
        Check(name, t.on) { onChange(t.copy(on = it)) }
        Column(Modifier.padding(start = 10.dp)) { ToneRow(name, t, from, to, onChange) }
    }
}
private fun PartColour.ui() = ToneUi(on, hue, sat, v)
private fun FxTone.ui() = ToneUi(on, hue, sat, v)

@Composable
private fun Notes(l: List<CharNote>, more: @Composable (CharNote) -> Unit = {}) {
    val c = LocalStudio.current
    if (l.isNotEmpty()) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (n in l) {
            val tint = when (n.level) { "stop" -> c.crimson; "warn" -> c.warn; else -> c.muted }
            Row { Ico(if (n.level == "info") "info" else "triangle-alert", Modifier.padding(top = 2.dp).size(15.dp), tint); Txt(n.text, Modifier.padding(start = 6.dp), size = 13.sp, color = tint) }
            more(n)
        }
    }
}

// 1 Karakter asal
@Composable
private fun BaseStep(s: MakerUi, a: MakerActions, d: Draft) {
    val c = LocalStudio.current
    Head("Pilih karakter asal")
    Txt("Karakter barumu bergerak dan menyerang seperti karakter ini.", size = 13.sp)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (b in CharCore.FIRST_BASES) {
            val on = b == d.base; val g = Roster.BASES[b]
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (on) c.crimsonWash else c.paper).border(1.dp, if (on) c.crimson else c.line, RoundedCornerShape(10.dp))
                .selectable(on, role = Role.RadioButton) { a.setBase(b) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val f = s.faces[b]
                Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) { if (f != null) Image(f, null, Modifier.fillMaxSize()) else Ico("user", Modifier.size(28.dp), c.muted) }
                Column(Modifier.padding(start = 10.dp).weight(1f)) { Txt(g.name, bold = true, color = if (on) c.crimson else c.ink); Txt(g.note, size = 12.sp, muted = true) }
                if (on) Ico("check", Modifier.padding(horizontal = 6.dp).size(20.dp), c.crimson)
            }
        }
    }
    Txt("Karakter lain menyusul setelah dicoba di game.", size = 12.sp, muted = true)
}

// 2 Nama
@Composable
private fun NameStep(a: MakerActions, d: Draft) {
    Head("Siapa namanya?")
    Field("Nama karakter", d.name) { v -> a.edit { it.copy(name = v.take(40)) } }
    Field("Nama pasukan (boleh kosong)", d.army) { v -> a.edit { it.copy(army = v.take(16)) } }
    Field("Nama Jepang (boleh kosong)", d.nameJa) { v -> a.edit { it.copy(nameJa = v.take(40)) } }
    Field("Nama pembuat", d.author) { v -> a.edit { it.copy(author = v.take(64)) } }
}

// 3 Tampilan
@Composable
private fun LookStep(s: MakerUi, a: MakerActions, d: Draft) {
    val m = d.model; val own = m != null || s.wantModel
    Head("Atur tampilannya")
    Box2("Bentuk badan") {
        Column { Radio("Pakai badan karakter asal", !own) { a.shape(false, false) }; Radio("Pakai model 3D buatanku", own) { a.shape(false, true) } }
        if (own) {
            Txt("Buat modelnya di Blender dengan rangka karakter asal. Rangkanya ada di file ini:", size = 13.sp)
            Buttons { Quiet("Unduh karakter asal (.glb)", "download") { a.original(false) }; Quiet("Pilih modelku (.glb)", "upload") { a.pickFile(false) } }
            if (m != null) {
                OwnFileRow(m.file, s.modelInfo, "Hapus model ini") { a.dropFile(false) }
                Column { Radio("Ganti seluruh badan", !m.add) { a.addToBody(false) }; Radio("Tambahkan ke badan asal (topi, jubah, dan lain-lain)", m.add) { a.addToBody(true) } }
                Check("Cerahkan gambar modelnya", m.bright) { a.bright(false, it) }
            }
            Notes(s.notes.filter { it.of == "model" })
        }
    }
    if (!s.ownColours) {
        for ((k, name) in s.parts) key(k) { ColourBox(name, d.colours[k]?.ui() ?: Pembuat.PART) { a.setColour(k, it) } }
        Txt("Warna kulit tidak ikut berubah.", size = 13.sp, muted = true)
    }
}
@Composable
private fun OwnFileRow(file: String, info: String, label: String, onDelete: () -> Unit) {
    val c = LocalStudio.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.surface2).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) { Txt(file, bold = true, maxLines = 2); if (info.isNotEmpty()) Txt(info, size = 12.sp, muted = true) }
        IconBtn("trash-2", label) { onDelete() }
    }
}

// 4 Senjata
@Composable
private fun WeaponStep(s: MakerUi, a: MakerActions, d: Draft) {
    val w = d.weapon; val f = w.own; val own = f != null || s.wantWeapon
    Head("Atur senjatanya")
    Txt("Berlaku untuk ketujuh senjatanya. Kekuatan tiap senjata tetap berbeda.", size = 13.sp)
    // with an own weapon and no scabbard nothing of the general's is left to colour
    if (f == null || w.sheath) ColourBox("Warna senjata", w.colour?.ui() ?: Pembuat.WEAPON) { a.setWeaponColour(it) }
    Box2("Bentuk senjata") {
        Column { Radio("Pakai senjata karakter asal", !own) { a.shape(true, false) }; Radio("Pakai senjata 3D buatanku", own) { a.shape(true, true) } }
        if (own) {
            Txt("Buat senjatanya di tempat dan arah yang sama dengan senjata asal ini:", size = 13.sp)
            Buttons { Quiet("Unduh senjata asal (.glb)", "download") { a.original(true) }; Quiet("Pilih senjataku (.glb)", "upload") { a.pickFile(true) } }
            if (f != null) {
                OwnFileRow(f.file, s.weaponInfo, "Hapus senjata ini") { a.dropFile(true) }
                Column { Check("Cerahkan gambar senjatanya", f.bright) { a.bright(true, it) }; Check("Tetap pakai sarung pedang karakter asal", w.sheath) { a.sheath(it) } }
            }
            Notes(s.notes.filter { it.of == "weapon" })
        }
    }
}

// 5 Gambar
@Composable
private fun PictureStep(s: MakerUi, a: MakerActions, d: Draft) {
    val on = d.cg != null; val b = d.faceBox
    Head("Gambar karakter")
    Buttons { Quiet("Pilih gambar", "image-up") { a.pickPicture() }; Quiet("Pakai foto model", "image") { a.photo() } }
    Txt("Paling bagus: gambar PNG dengan latar kosong, seluruh badan atau setengah badan.", size = 12.sp, muted = true)
    Box2("Letak wajah") {
        Place("Kiri / kanan", b.x, 0f..440f, on) { a.setFace(b.copy(x = it)) }
        Place("Atas / bawah", b.y, 0f..400f, on) { a.setFace(b.copy(y = it)) }
        Place("Besar", b.s, 60f..400f, on) { a.setFace(b.copy(s = it)) }
    }
    Buttons { Quiet("Pilih lambang (boleh kosong)", "image-up") { a.pickCrest() }; if (d.kamon != null) Ghost("Hapus lambang", "trash-2") { a.dropCrest() } }
    if (CharCore.ownThings(d)) Box2("Dari mana gambar dan modelnya?") {
        Field("", d.source, modifier = Modifier.semantics { contentDescription = "Dari mana gambar dan modelnya?" }) { v -> a.edit { it.copy(source = v.take(200)) } }
        Check("Gambar dan modelnya buatanku, atau aku punya izin untuk memakainya.", d.mine) { v -> a.edit { it.copy(mine = v) } }
    }
    Txt("Seperti ini di game", bold = true, size = 14.sp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        Shown(s.grid, "Layar pilih karakter", Modifier.weight(0.42f).aspectRatio(192f / 400), sharp = true)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Shown(s.big, "Gambar besar", Modifier.fillMaxWidth().aspectRatio(408f / 350)); Shown(s.bust, "Wajah saat bertarung", Modifier.size(96.dp))
        }
    }
}
@Composable
private fun Place(label: String, v: Double, range: ClosedFloatingPointRange<Float>, on: Boolean, onChange: (Double) -> Unit) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxWidth()) {
        Txt(label, size = 13.sp, muted = !on)
        Slider(v.toFloat().coerceIn(range), { onChange((it / 2).roundToInt() * 2.0) }, Modifier.heightIn(max = 48.dp).semantics { contentDescription = label }, enabled = on, valueRange = range,
            colors = SliderDefaults.colors(thumbColor = c.crimson, activeTrackColor = c.crimson, inactiveTrackColor = c.line))
    }
}
@Composable
private fun Shown(p: ImageBitmap?, label: String, modifier: Modifier, sharp: Boolean = false) {
    val c = LocalStudio.current
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(Brush.radialGradient(listOf(c.stage2, c.stage)))) {
        if (p != null) Image(p, label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = if (sharp) FilterQuality.Medium else FilterQuality.Low)
    }
}

// 6 Kekuatan
@Composable
private fun StrengthStep(s: MakerUi, a: MakerActions, d: Draft) {
    val c = LocalStudio.current; val e = d.expert; val i = s.info?.takeIf { it.base == d.base }
    Head("Seberapa kuat?")
    for ((k, name) in STRENGTHS) Box2(name) {
        val now = when (k) { "health" -> d.strength.health; "attack" -> d.strength.attack; else -> d.strength.defense }
        Row(Modifier.semantics { contentDescription = name }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((v, label) in listOf("weak" to "Lemah", "normal" to "Biasa", "strong" to "Kuat")) {
                val on = v == now
                Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (on) c.crimsonWash else c.paper).border(1.dp, if (on) c.crimson else c.line, RoundedCornerShape(10.dp))
                    .selectable(on, role = Role.RadioButton) { a.strength(k, v) }.heightIn(min = 52.dp).semantics { if (on) stateDescription = "dipilih" }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Txt(label, bold = on, color = if (on) c.crimson else c.ink); if (on) s.now[k]?.let { Txt(Pembuat.number(it), size = 12.sp, muted = true) }
                }
            }
        }
    }
    Select("Teman yang ikut bertarung", listOf(-1 to "Tidak ada") + CharCore.ALLIES.filter { it != d.base }.map { it to Roster.BASES[it].name }, d.ally) { v -> a.edit { it.copy(ally = v) } }
    var open by remember { mutableStateOf(e != null || foldsOpen) }
    FoldLine("Isi angka sendiri", open, { open = it }) {
        val x = e ?: Expert()
        fun show(v: Double?) = if (v == null || v == 0.0) "" else v.toLong().toString()
        fun read(t: String) = t.filter { it in '0'..'9' }.take(5).toDoubleOrNull()
        Field("Kesehatan", show(x.hp), i?.hp?.toLong()?.toString() ?: "", number = true) { a.expert(x.copy(hp = read(it))) }
        Field("Serangan", show(x.attack), i?.attack?.toLong()?.toString() ?: "", number = true) { a.expert(x.copy(attack = read(it))) }
        Field("Pertahanan", show(x.defense), i?.defense?.toLong()?.toString() ?: "", number = true) { a.expert(x.copy(defense = read(it))) }
    }
}

// 7 Jurus
@Composable
private fun MovesStep(s: MakerUi, a: MakerActions, d: Draft) {
    if (Moves.canMix(d.base)) SkillBoxes(a, d)
    Head("Atur efeknya")
    Txt("Warna untuk cahaya, tebasan, dan ledakan dari serangannya.", size = 13.sp)
    val f = CharFx.read(d.fx); val c = LocalStudio.current
    for (two in CharFx.GROUPS.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (g in two) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(4f / 3).clip(RoundedCornerShape(10.dp)).background(Color(0xFF101218))) { s.fxPics[g]?.let { Image(it, FX_NAMES[g], Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
            Text(FX_NAMES.getValue(g), color = c.muted, fontSize = 12.sp)
        }
    }
    ColourBox("Warna semua efek", f.all?.ui() ?: Pembuat.EFFECTS, 0.2, 2.0) { a.fxAll(it) }
    fun way(g: String) = f.from[g]?.toString() ?: f.groups[g]?.let { if (it.on) "own" else "game" } ?: "all"
    var open by remember { mutableStateOf(foldsOpen || CharFx.GROUPS.any { way(it) != "all" }) }
    FoldLine("Atur per serangan", open, { open = it }) {
        val others = s.fxOthers.map { (i, n) -> i.toString() to n }; val heads = others.firstOrNull()?.let { mapOf(it.first to "Efek dari karakter lain") } ?: emptyMap()
        for (g in CharFx.GROUPS) key(g) {
            Box2(FX_NAMES.getValue(g)) {
                Select("Efek", listOf("all" to "Sama dengan warna semua efek", "game" to "Warna asli", "own" to "Warna sendiri") + others, way(g), heads = heads) { a.fxGroup(g, it) }
                if (way(g) == "own") ToneRow(FX_NAMES.getValue(g), f.groups.getValue(g).ui(), 0.2, 2.0) { a.fxTone(g, it) }
            }
        }
    }
}
@Composable
private fun SkillBoxes(a: MakerActions, d: Draft) {
    val m = d.moves ?: Moves.plain(d.base); val none = "" to "Tidak ada"
    Head("Atur jurusnya")
    Txt("Pilih jurus untuk tiap tombol. Jurus kedua keluar kalau tombolnya ditekan lagi.", size = 13.sp)
    for (k in Moves.SKILLS) key(k) {
        val l = m.skills[k] ?: listOf(k)
        Box2("Tombol ${Moves.BUTTONS.getValue(k).name}") {
            Moves.offers(d.base, k, l).forEachIndexed { i, can ->
                Select(if (i > 0) "Ditekan lagi" else "Ditekan", (if (i > 0) listOf(none) else emptyList()) + can.map { it to skillName(it) }, l.getOrNull(i) ?: "") { v ->
                    // nothing here: nothing after it either; each skill once on a button; one that lies alone stays alone
                    val n = (if (v.isEmpty()) l.take(i) else l.take(i) + v + l.drop(i + 1)).distinct()
                    a.setMoves(m.copy(skills = m.skills + (k to n.take(Moves.offers(d.base, k, n).size))), v)
                }
            }
        }
    }
    if (Moves.canCombo(d.base)) Box2("Combo \u25A1") {
        Select("Jumlah pukulan", (1..Moves.GENS.getValue(d.base).chain).map { it to it.toString() }, m.chain) { a.setMoves(m.copy(chain = it)) }
        Select("Setelah pukulan terakhir", listOf(none) + Moves.offers(d.base, null)[0].map { it to skillName(it) }, m.finish ?: "") { v -> a.setMoves(m.copy(finish = v.ifEmpty { null }), v) }
    }
    Ghost("Kembalikan jurus asli", "rotate-ccw", enabled = d.moves != null) { a.setMoves(null) }
}

// 8 Periksa & simpan
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SaveStep(s: MakerUi, a: MakerActions) {
    val stop = s.check.any { it.level == "stop" }
    Head("Periksa & simpan")
    if (!stop) Report(listOf(ReportLine("Karakter siap disimpan.", 'k')))
    Notes(s.check) { if (it.code == "ID_LONG") Quiet("Pendekkan kode") { a.shorten() } }
    Primary("Simpan karakter", "download", enabled = !stop) { a.save() }
    // the answer comes under the button: brought into view, it is easily missed below the fold
    val see = remember { BringIntoViewRequester() }
    LaunchedEffect(s.saved) { if (s.saved != null) see.bringIntoView() }
    s.saved?.let { (name, kb) ->
        Column(Modifier.fillMaxWidth().bringIntoViewRequester(see), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Report(listOf(ReportLine("Tersimpan: $name (${Pembuat.number(kb)} KB)", 'k'), ReportLine("Karakter ini belum dicoba di dalam game. Karakter ini buatan pemain dan belum diperiksa oleh SB3Utage.", 'w')))
            Txt("Mau membagikannya? Kirim ke Mod Library. Di sana karaktermu diperiksa dulu sebelum bisa dipakai orang lain.", size = 13.sp)
            Txt("Untuk sekarang jangan dipakai saat bermain berdua lewat internet.", size = 13.sp)
        }
    }
}
