// The Mod wizard (index.html #modView): Info (form, tested bases, preview picture) -> Perubahan (the list, how textures
// travel, HD names and mips) -> Periksa (built, applied again, its data checked for what crashes the game) -> Ekspor
// (.sb3umod, Kirim ke Library, Riivolution zip, Dolphin texture zip); "Buka .sb3umod" opens a package into the studio.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val STEPS = listOf("Info", "Perubahan", "Periksa", "Ekspor")

@Composable
fun ModScreen(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("Paket mod", Modifier.weight(1f), bold = true, size = 22.sp)
                Quiet("Buka .sb3umod", "folder-open") { a.openPackage() }
            }
            // the steps
            // four equal boxes: the number, the step's name on one line, its summary
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                STEPS.forEachIndexed { i, s ->
                    val on = ui.step == i; val done = i < ui.step
                    Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(if (on) c.crimsonWash else c.paper)
                        .border(1.dp, if (on) c.crimson else c.line, RoundedCornerShape(8.dp)).clickable { a.setStep(i) }.heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 5.dp)) {
                        Text("${i + 1}", fontSize = 10.sp, color = if (on) c.crimson else c.muted, maxLines = 1, lineHeight = 12.sp)
                        Text(s, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (on) c.crimson else if (done) c.ok else c.ink, maxLines = 1,
                            softWrap = false, overflow = TextOverflow.Ellipsis)
                        Text(summary(ui, i), fontSize = 10.sp, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 13.sp)
                    }
                }
            }
            when (ui.step) {
                0 -> InfoStep(ui, a)
                1 -> ChangesStep(ui, a)
                2 -> CheckStep(ui, a)
                else -> ExportStep(ui, a)
            }
        }
        HorizontalDivider(color = c.line)
        Row(Modifier.fillMaxWidth().background(c.paper).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Ghost("Kembali", "arrow-left", enabled = ui.step > 0) { a.back() }
            Box(Modifier.weight(1f))
            if (ui.step < STEPS.size - 1) Primary("Lanjut", "arrow-right", small = true) { a.next() }
        }
    }
}

private fun summary(ui: UiState, i: Int): String = when (i) {
    0 -> if (ui.form.name.isNotBlank()) "${ui.form.name} ${ui.form.version}" else "nama, versi, gambar"
    1 -> if (ui.changes.isNotEmpty()) "${ui.changes.size} file, ${ui.changes.sumOf { maxOf(1, it.rows.size) }} perubahan" else "belum ada"
    2 -> if (ui.checked) ui.checkedSum.ifEmpty { "lolos" } else "belum"
    else -> ".sb3umod, Dolphin"
}

@Composable
private fun InfoStep(ui: UiState, a: StudioActions) {
    val f = ui.form
    Field("ID", f.id, "masamune-merah", tip = "Nama unik untuk mesin: huruf kecil, angka, - dan _. Contoh: masamune-merah. Jangan diganti saat merilis versi baru.") { a.setForm(f.copy(id = it)) }
    Field("Nama", f.name, "Masamune Jaket Merah") { a.setForm(f.copy(name = it)) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Versi", f.version, tip = "Naikkan setiap kali merilis ulang, misalnya 1.0 lalu 1.1. Aplikasi membandingkannya seperti versi aplikasi (1.10 lebih baru dari 1.9).",
            modifier = Modifier.weight(1f)) { a.setForm(f.copy(version = it)) }
        Field("Pembuat", f.author, modifier = Modifier.weight(1f)) { a.setForm(f.copy(author = it)) }
    }
    Field("Deskripsi", f.description, lines = 2) { a.setForm(f.copy(description = it)) }
    Field("Lisensi", f.license, "opsional, misal CC BY 4.0", tip = "Opsional. Misalnya CC BY 4.0 supaya orang lain boleh membagikan ulang dengan menyebut namamu.") { a.setForm(f.copy(license = it)) }
    Box2("Sudah diuji di", "Base = game yang dipakai pemain: disc Jepang asli, atau Jepang + patch terjemahan. Centang yang sudah kamu coba sendiri.") {
        for ((tag, label) in ui.baseTags) Check("$label  ($tag)", tag in ui.tested) { a.setTested(tag, it) }
        Check("Hanya boleh dimainkan di base yang dicentang", ui.basesOnly) { a.setBasesOnly(it) }
    }
    Box2("Gambar pratinjau", "Tampil di daftar mod aplikasi. Diambil dari tampilan 3D Karakter; kamu juga bisa memilih gambar sendiri.") {
        val c = LocalStudio.current
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Brush.radialGradient(listOf(c.stage2, c.stage))), contentAlignment = Alignment.Center) {
            val p = ui.preview
            if (p != null) Image(p, "Pratinjau mod", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Ico("camera", Modifier.padding(4.dp), c.onStageMuted)
        }
        Buttons {
            Quiet("Dari Karakter", "camera") { a.previewFromChar() }
            Quiet("Pilih gambar", "image-up") { a.previewPick() }
            Ghost("Hapus") { a.previewClear() }
        }
        Txt(ui.previewInfo, size = 12.sp, muted = true)
    }
}

@Composable
private fun ChangesStep(ui: UiState, a: StudioActions) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt("Perubahan di mod ini", Modifier.weight(1f), bold = true, size = 17.sp)
        IconBtn("undo-2", "Urungkan", ui.canUndo) { a.undo() }
        IconBtn("redo-2", "Ulangi", ui.canRedo) { a.redo() }
    }
    ChangeList(ui, a, "Belum ada perubahan.")
    Select("Tekstur yang diubah dikirim sebagai", listOf("a" to "Ganti di file game (Wii, Dolphin, SB3Utage)", "b" to "Paket tekstur HD (Dolphin & SB3Utage, bukan Wii asli)"), ui.texMode) { a.setTexMode(it) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt("Tekstur yang ukurannya diubah (HD) hanya ikut di paket tekstur HD.", Modifier.weight(1f), size = 12.sp, muted = true)
        Tip("Ganti di file game: jalan di Wii asli, Dolphin dan aplikasi SB3Utage. Paket tekstur HD: untuk tekstur lebih besar dari aslinya, hanya Dolphin dan aplikasi SB3Utage.")
    }
    Box2("Paket tekstur HD", "Dolphin dan aplikasi mengenali tekstur HD dari nama yang dihitung dari tekstur game. Patch terjemahan mengubah banyak tekstur (terutama menu), jadi namanya berbeda per base.") {
        Select("Nama tekstur untuk", listOf(false to "Base yang dipilih (kanan atas)", true to "JP dan base terjemahan (dua salinan bila berbeda)"), ui.hdBoth) { a.setHdBoth(it) }
        Check("Sertakan level mip (_mip1, _mip2 …)", ui.hdMips, tip = "Tekstur model game punya beberapa level mip. Dengan level mip, tekstur HD tidak berkedip saat jauh, di Dolphin maupun di HP.") { a.setHdMips(it) }
        Report(ui.hdWarn)
    }
}

@Composable
private fun CheckStep(ui: UiState, a: StudioActions) {
    Txt("Periksa paket", bold = true, size = 17.sp)
    Txt("Paket dibuat lalu diterapkan ulang ke game-mu, persis seperti di aplikasi. Isinya juga dicek untuk data yang bisa membuat game crash. Kalau ada masalah, terlihat di sini sebelum dibagikan.", size = 13.sp, muted = true)
    Primary("Periksa sekarang", "shield-check") { a.check() }
    if (ui.checkError.isNotEmpty()) Note('e', "", ui.checkError)
    ui.check?.let { CheckResult(it, a) }
}

/** the check in one sentence, the heavy models with a way out, everything else folded */
@Composable
private fun CheckResult(r: CheckUi, a: StudioActions) {
    if (r.title.isNotEmpty() || r.text.isNotEmpty()) Note(r.kind, r.title, r.text)
    // what to do is the point of the check: on the page, not in the folded part
    for ((what, todo) in r.advice) Text(androidx.compose.ui.text.buildAnnotatedString {
        pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold)); append(what); pop(); append(" $todo") }, Modifier.padding(start = 12.dp), color = LocalStudio.current.ink, fontSize = 14.sp, lineHeight = 19.sp)
    if (r.heavy.isNotEmpty()) {
        val c = LocalStudio.current
        Note('w', "Modelnya berat.", "Poligonnya jauh lebih banyak dari aslinya. HP dengan RAM kecil bisa lambat, atau game tertutup sendiri. Mod tetap bisa dibagikan, dan pemain melihat tanda \"Model berat\".")
        for (m in r.heavy) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Txt(m.name, bold = true, size = 14.sp, maxLines = 1); Txt("${m.times} kali ukuran aslinya.", size = 12.sp, color = c.warn) }
            if (m.path != null) Quiet("Ringankan", "layers") { a.lighten(m.path, m.member) }
        }
        Fold("Cara lain, di Blender") {
            for (m in r.heavy) Txt("${m.name}: tambahkan modifier Decimate dengan Ratio sekitar ${m.ratio}, lalu impor lagi.", size = 13.sp)
            Txt("Kurangi dulu bagian yang jarang terlihat: sisi dalam baju, bagian bawah kaki, dan lekuk kecil yang sudah ada di tekstur.", size = 13.sp)
        }
    }
    if (r.details.isNotEmpty()) Fold("Rincian") { for (d in r.details) Txt(d, size = 12.sp) }
}

/** <details>: a line that opens what is under it */
@Composable
private fun Fold(title: String, content: @Composable () -> Unit) {
    val c = LocalStudio.current
    var open by remember { mutableStateOf(foldsOpen) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { open = !open }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico(if (open) "chevron-down" else "chevron-right", Modifier.size(16.dp), c.muted); Txt("  $title", size = 14.sp, muted = true)
        }
        if (open) Column(Modifier.padding(start = 24.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
}
/** the screenshot tests open the folded parts too */
var foldsOpen = false

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ExportStep(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    Txt("Ekspor", bold = true, size = 17.sp)
    Card(".sb3umod", "package", "Untuk menu Mods aplikasi SB3Utage 1.0.8.1 ke atas. Ini yang dibagikan.", Modifier.fillMaxWidth())
    Primary("Ekspor .sb3umod", "download", small = true) { a.exportPackage() }
    Card("Kirim ke Library Mod", "package", "Mod baru, atau versi baru dari mod yang sudah ada: nomor versinya naik sendiri. Perlu masuk di halaman Kreator.", Modifier.fillMaxWidth())
    Primary("Kirim ke Library", "upload", small = true) { a.sendToLibrary() }
    // the answer comes under the button: brought into view, it is easily missed below the fold
    val see = remember { BringIntoViewRequester() }
    LaunchedEffect(ui.exportNote, ui.sent) { if (ui.exportNote != null || ui.sent != null) see.bringIntoView() }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(see), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    ui.exportNote?.let { CheckResult(it, a) }
    ui.sent?.let { where ->
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.surface2).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt("1. File modnya sudah ada di HP:", size = 13.sp); Txt(where, size = 13.sp, bold = true)
            Txt("2. Di halaman Kreator, masuk dulu, lalu ketuk \"File .sb3umod\" dan pilih file itu.", size = 13.sp)
            Txt("3. Lihat sekali lagi, lalu kirim. Belum ada yang terkirim sebelum itu.", size = 13.sp)
            Primary("Lanjut ke halaman Kreator", "external-link") { a.openLibrary() }
        }
    }
    }
    Card("Tes di Dolphin", "play", "Zip Riivolution: ekstrak ke folder Load/Riivolution Dolphin, lalu Start with Riivolution Patches. Bisa juga untuk Wii, atau disalin ke folder SB3Utage/Riivolution di HP.", Modifier.fillMaxWidth())
    Quiet("Zip Riivolution", "file-archive") { a.exportRiivolution() }
    Card("Paket tekstur HD", "images", "Zip untuk Load/Textures Dolphin (Load Custom Textures), atau di SB3Utage lewat Pengaturan › Tekstur. Nama mengikuti base yang dipilih di atas.", Modifier.fillMaxWidth())
    Quiet("Zip tekstur Dolphin", "download") { a.exportDolphin() }
    if (ui.modLog.isNotEmpty()) Text(ui.modLog, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.surface2).padding(10.dp),
        fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = c.ink)
}

