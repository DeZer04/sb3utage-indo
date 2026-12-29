// The Model 3D tab of Karakter (index.html #tab-m3d): how heavy the model is, "Ringankan" (fewer triangles, a small mode
// that takes the panel over until it is closed), the .glb export for Blender, the model's parts, and the .glb import with
// its warnings, how it is attached, its place (steps, typed numbers or a finger on the 3D view) and its material.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dezer04.sb3umodstudio.core.idNum
import io.github.dezer04.sb3umodstudio.core.jsNum
import io.github.dezer04.sb3umodstudio.core.studio.ImportForm
import io.github.dezer04.sb3umodstudio.core.studio.LightTool
import io.github.dezer04.sb3umodstudio.core.studio.Meter

@Composable
internal fun Model3dPanel(ui: UiState, a: StudioActions) {
    // its own scroll position per mode: an import or Ringankan starts at its top
    val scroll = androidx.compose.runtime.key(ui.imp != null, ui.light != null) { rememberScrollState() }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (ui.model == null) { Txt("Buka modelnya dulu (karakter atau senjata).", size = 13.sp, muted = true); return@Column }
        if (ui.light != null) { LightPane(ui, a, ui.light!!); return@Column }
        // a chosen .glb has the panel to itself until it is added or dropped: its fields are not far below the part list
        ui.imp?.let { i ->
            Section3("Impor .glb", "Aksesori baru (topi, jubah, sayap) atau mesh pengganti satu bagian. Model dari Blender: File › Export › glTF 2.0 (.glb).") { ImportPane(ui, a, i) }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { for (m in ui.m3dBudget) MeterRow(m) }
            return@Column
        }
        ui.m3dHeavy?.let { times ->
            Note('w', "Model berat:", "$times kali ukuran aslinya. Di HP dengan RAM kecil bisa lambat.") { Quiet("Ringankan", "layers") { a.openLight() } }
        }
        Section3("Ubah model ini", "Langsung di sini, tanpa Blender. Bisa diurungkan.") {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, LocalStudio.current.line, RoundedCornerShape(12.dp)).background(LocalStudio.current.paper)
                .clickable { a.openLight() }.heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Ico("layers", Modifier.size(22.dp), LocalStudio.current.crimson)
                Column(Modifier.weight(1f).padding(start = 12.dp)) { Txt("Ringankan", bold = true); Txt("Kurangi segitiga", size = 12.sp, muted = true) }
                Ico("chevron-right", Modifier.size(18.dp), LocalStudio.current.muted)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { for (m in ui.m3dBudget) MeterRow(m) }
        Section3("Ekspor ke Blender", "File .glb berisi mesh, UV, tulang dengan nama asli game, bobot skin dan tekstur warna. 1 unit Blender = 1 meter = 100 cm game. Lihat Panduan › Blender.") {
            Quiet("Ekspor .glb", "download") { a.exportGlb() }
        }
        Section3("Bagian model", "Sembunyikan = bagian tidak digambar (geometrinya tetap). Hapus = dibuang dari model. Ganti = mesh dari .glb menggantikannya.") { Parts(ui, a) }
        Section3("Impor .glb", "Aksesori baru (topi, jubah, sayap) atau mesh pengganti satu bagian. Model dari Blender: File › Export › glTF 2.0 (.glb).") {
            Primary("Pilih file .glb", "upload", small = true) { a.pickGlb(null) }
            if (ui.m3dResult.isNotEmpty()) Txt(ui.m3dResult, size = 12.sp)
        }
    }
}

@Composable
private fun Section3(title: String, tip: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) { Txt(title, bold = true, size = 15.sp); Tip(tip) }
    content()
}

/** a coloured box: a bold start, a sentence, something to press */
@Composable
internal fun Note(kind: Char, title: String, text: String, action: (@Composable () -> Unit)? = null) {
    val c = LocalStudio.current; val tint = when (kind) { 'e' -> c.crimson; 'w' -> c.warn; 'k' -> c.ok; else -> c.muted }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, tint, RoundedCornerShape(10.dp)).background(c.paper).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row {
            Ico(when (kind) { 'k' -> "circle-check"; ' ' -> "info"; else -> "triangle-alert" }, Modifier.size(18.dp).padding(top = 2.dp), tint)
            Text(androidx.compose.ui.text.buildAnnotatedString {
                if (title.isNotEmpty()) { pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold, color = tint)); append(title); pop(); if (text.isNotEmpty()) append(" ") }
                append(text)
            }, Modifier.padding(start = 8.dp), color = c.ink, fontSize = 14.sp, lineHeight = 19.sp)
        }
        action?.invoke()
    }
}

@Composable
private fun MeterRow(m: Meter) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxWidth()) {
        Row { Txt(m.label, Modifier.weight(1f), size = 13.sp); Txt(m.value, size = 13.sp, bold = true, color = if (m.warn) c.warn else c.ink) }
        m.part?.let { p ->
            Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(5.dp).clip(RoundedCornerShape(3.dp)).background(c.line)) {
                Box(Modifier.fillMaxWidth(p.coerceIn(0.02f, 1f)).fillMaxHeight().background(if (m.warn) c.warn else c.crimson))
            }
        }
    }
}

/** the model's parts; while a .glb waits (f = its form): what becomes of each, and only the eye to press */
@Composable
private fun Parts(ui: UiState, a: StudioActions, f: ImportForm? = null) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, c.line, RoundedCornerShape(12.dp)).background(c.paper)) {
        ui.m3dParts.forEachIndexed { i, p ->
            if (i > 0) HorizontalDivider(color = c.line)
            val goes = f != null && f.replace && (f.target == "*" || f.target == p.name)
            Row(Modifier.fillMaxWidth().background(if (p.name == ui.m3dPicked) c.crimsonWash else Color.Transparent).clickable { a.flashPart(p.name) }.heightIn(min = if (f != null) 48.dp else 56.dp)
                .padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt(p.name, size = 14.sp, bold = true, maxLines = 1, color = if (p.hidden || goes) c.muted else c.ink)
                    Txt("${idNum(p.tris)} segitiga · ${if (goes) "akan diganti file ini" else if (p.hidden) "disembunyikan" else if (f != null) "tetap" else p.materials.joinToString(", ")}", size = 12.sp, muted = true, maxLines = 1)
                }
                if (!goes) IconBtn("eye", if (p.hidden) "Tampilkan ${p.name}" else "Sembunyikan ${p.name}", tint = if (p.hidden) c.muted else c.ink) { a.togglePart(p.name, p.hidden) }
                if (f == null) {
                    IconBtn("upload", "Ganti ${p.name} dengan .glb") { a.pickGlb(p.name) }
                    IconBtn("trash-2", "Hapus ${p.name}") { a.deletePart(p.name) }
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ Ringankan
@Composable
private fun LightPane(ui: UiState, a: StudioActions, l: LightUi) {
    val c = LocalStudio.current; val v = ui.lightView
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt("Ringankan", bold = true, size = 17.sp)
        Tip("Titik yang tersisa tidak berubah: tekstur, warna dan bobot tulangnya tetap. Sambungan antar bagian dan tepi tekstur dijaga.")
        Box(Modifier.weight(1f)); IconBtn("x", "Tutup Ringankan") { a.closeLight() }
    }
    SliderRow("Sisa segitiga", ui.lightKeep, 5..100, "${ui.lightKeep}%") { a.setLight(ui.lightPart, it, ui.lightDrop) }
    if (v != null) {
        MeterRow(Meter("Segitiga", "${idNum(v.tris0)} → ${idNum(v.tris1)}", v.tris1.toFloat() / maxOf(1, v.tris0)))
        MeterRow(Meter("Ukuran model", "${v.kb0} → ${v.kb1 ?: "…"} KB", minOf(1f, v.sizePart)))
        if (v.title.isNotEmpty() || v.text.isNotEmpty()) Note(v.kind, v.title, v.text)
    }
    Buttons {
        Primary("Terapkan", "check", small = true, enabled = v?.canApply == true) { a.applyLight() }
        if (l.canFit) Quiet("Cari yang pas", "wand-sparkles") { a.fitLight() }
        // held down: the model as it is now, to compare
        Row(Modifier.clip(RoundedCornerShape(10.dp)).pointerInput(Unit) { detectTapGestures(onPress = { a.holdLight(true); tryAwaitRelease(); a.holdLight(false) }) }
            .semantics { contentDescription = "Tahan untuk melihat model sebelum diringankan" }.heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico("eye", Modifier.size(16.dp), c.crimson); Txt("  Tahan: sebelum", color = c.crimson, size = 14.sp)
        }
    }
    Select("Bagian", l.parts.map { it.name to it.label }, ui.lightPart) { a.setLight(it, ui.lightKeep, ui.lightDrop) }
    Txt("Ketuk bagian di model untuk memilihnya; ketuk lagi untuk semua bagian.", size = 12.sp, muted = true)
    Check("Lihat garis segitiga", ui.lightLines) { a.setLightLines(it) }
    if (l.hiddenTris > 0 && l.canDrop) Check("Buang juga bagian yang disembunyikan (${idNum(l.hiddenTris)} segitiga)", ui.lightDrop) { a.setLight(ui.lightPart, ui.lightKeep, it) }
}

// ------------------------------------------------------------------------------------------------ the import
val UNITS = listOf(100.0 to "meter (Blender, glTF)", 1.0 to "sentimeter", 10.0 to "desimeter")

@Composable
fun ImportPane(ui: UiState, a: StudioActions, i: ImportUi) {
    val f = ui.impForm; val c = LocalStudio.current
    fun set(n: ImportForm) = a.setImport(n)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, c.line, RoundedCornerShape(12.dp)).background(c.paper).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Txt(i.info, size = 13.sp)
        Report(i.warnings.map { ReportLine(it.text, if (it.kind == 'i') ' ' else it.kind) })
        Select("Jadikan", listOf(false to "Aksesori baru", true to "Ganti bagian…"), f.replace) { set(f.copy(replace = it)) }
        if (f.replace) Select("Bagian yang diganti", i.parts, f.target) { set(f.copy(target = it)) }
        // the model's own parts stay in sight: nothing is gone before "Tambahkan ke mod"
        Txt("Bagian model sekarang", bold = true, size = 14.sp)
        Parts(ui, a, f)
        Select("Pasang", listOf(false to "Kaku, ikut satu tulang") + if (i.skinned) listOf(true to "Skinning (bobot dari .glb)") else emptyList(), f.skin) { set(f.copy(skin = it)) }
        if (!f.skin) Select("Tulang", i.joints, f.joint) { set(f.copy(joint = it)) }
        else Select("Pengaruh tulang per titik (maks)", (1..4).map { it to it.toString() }, f.maxInf) { set(f.copy(maxInf = it)) }
        Select("Satuan file", if (UNITS.any { it.first == f.unit }) UNITS else UNITS + (f.unit to "${jsNum(f.unit)} cm"), f.unit) { set(f.copy(unit = it)) }

        HorizontalDivider(color = c.line)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("Posisi", bold = true); Tip("Geser, putar dan skalakan dengan angka di sini (cm dan derajat, dari posisi di file), atau nyalakan \"Seret di tampilan 3D\" lalu seret dengan satu jari.")
            Box(Modifier.weight(1f)); Ghost("Reset") { a.resetImport() }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((k, t) in listOf("move" to "Geser", "turn" to "Putar", "scale" to "Skala")) Seg(t, ui.impMode == k, Modifier.weight(1f)) { a.setImportMode(k, ui.impDrag) }
        }
        when (ui.impMode) {
            "move" -> { Stepper("X", f.px, 0.5, " cm") { set(f.copy(px = it)) }; Stepper("Y", f.py, 0.5, " cm") { set(f.copy(py = it)) }; Stepper("Z", f.pz, 0.5, " cm") { set(f.copy(pz = it)) } }
            "turn" -> { Stepper("Putar X", f.rx, 5.0, "°") { set(f.copy(rx = it)) }; Stepper("Putar Y", f.ry, 5.0, "°") { set(f.copy(ry = it)) }; Stepper("Putar Z", f.rz, 5.0, "°") { set(f.copy(rz = it)) } }
            else -> Stepper("Skala", f.scale, 5.0, "%", min = 1.0) { set(f.copy(scale = it)) }
        }
        Check("Seret di tampilan 3D", ui.impDrag) { a.setImportMode(ui.impMode, it) }

        HorizontalDivider(color = c.line)
        Row(verticalAlignment = Alignment.CenterVertically) { Txt("Material", bold = true); Tip("Material baru disalin dari material model yang dipilih. Tanpa kilau: tidak memakai env map (kilau logam), jadi warna gelap tetap gelap.") }
        Select("Salin dari", i.materials.map { it to it }, f.material) { set(f.copy(material = it)) }
        Select("Tekstur", listOf("glb" to "Dari file .glb", "base" to "Tekstur material itu (tanpa tekstur baru)", "png" to "PNG lain…"), f.tex) { set(f.copy(tex = it)) }
        if (f.tex == "png") Row(verticalAlignment = Alignment.CenterVertically) {
            Quiet("Pilih PNG", "image-up") { a.pickImportPng() }
            Txt(ui.impPng ?: "Belum ada gambar.", Modifier.padding(start = 10.dp), size = 12.sp, muted = true)
        }
        if (f.tex != "base") Select("Ukuran tekstur", listOf(128, 256, 512, 1024).map { it to it.toString() }, f.texSize) { set(f.copy(texSize = it)) }
        Check("Tanpa kilau logam (env map)", f.noEnv) { set(f.copy(noEnv = it)) }
        Check("Potongan transparan (alpha test)", f.alphaTest) { set(f.copy(alphaTest = it)) }
        Check("Dua sisi", f.doubleSided) { set(f.copy(doubleSided = it)) }
        Buttons {
            Primary("Tambahkan ke mod", "check", small = true, enabled = i.ok && (f.tex != "png" || ui.impPng != null)) { a.applyImport() }
            Ghost("Batal") { a.cancelImport() }
        }
    }
}

/** one of a row of choices */
@Composable
internal fun Seg(text: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = LocalStudio.current
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(if (on) c.crimsonWash else c.paper).border(1.dp, if (on) c.crimson else c.line, RoundedCornerShape(10.dp)).clickable { onClick() }
        .heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 14.sp, color = if (on) c.crimson else c.ink, fontWeight = if (on) FontWeight.SemiBold else null, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** − number + : steps with the thumbs, or a typed number */
@Composable
internal fun Stepper(label: String, value: Double, step: Double, unit: String, min: Double = -100000.0, onChange: (Double) -> Unit) {
    val c = LocalStudio.current
    // what is being typed stays as typed ("-", "2,") until the value changes from elsewhere
    var text by remember { mutableStateOf(jsNum(value)) }
    var shown by remember { mutableStateOf(value) }
    if (shown != value) { shown = value; if (text.replace(',', '.').toDoubleOrNull() != value) text = jsNum(value) }
    fun go(d: Double) { val v = maxOf(min, Math.round((value + d) * 10) / 10.0); shown = v; text = jsNum(v); onChange(v) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Txt(label, Modifier.width(72.dp), size = 14.sp)
        StepBtn("−", "$label kurang") { go(-step) }
        BasicTextField(text, { t -> text = t; t.replace(',', '.').toDoubleOrNull()?.let { v -> if (v >= min && Math.abs(v) < 1e5) { shown = v; onChange(v) } } }, singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.ink, fontSize = 16.sp, textAlign = TextAlign.Center), cursorBrush = SolidColor(c.crimson),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp).semantics { contentDescription = label },
            decorationBox = { inner -> Box(Modifier.heightIn(min = 48.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, c.line, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) { inner() } })
        Txt(unit, Modifier.width(30.dp), size = 13.sp, muted = true)
        StepBtn("+", "$label tambah") { go(step) }
    }
}
@Composable
private fun StepBtn(sign: String, label: String, onClick: () -> Unit) {
    val c = LocalStudio.current
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, c.line, RoundedCornerShape(10.dp)).background(c.surface2).clickable { onClick() }.semantics { contentDescription = label },
        contentAlignment = Alignment.Center) { Text(sign, color = c.ink, fontSize = 20.sp) }
}
