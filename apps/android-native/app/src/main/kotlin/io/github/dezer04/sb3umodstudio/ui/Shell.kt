// The studio's shell on a phone (shell.js + index.html): the app bar (Beta tag, base chip, theme, help, site menu with
// the game's name), the section in the middle, the status bar (busy text, errors, undo / redo, "Perubahan [n]"), the
// bottom navigation, toasts, the Perubahan drawer with Riwayat, and the help / base / confirm dialogs.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val SITE = "https://dezer04.github.io/sb3utage-indo/"
/** the web studio: it has every section, and the guide that is kept up to date */
const val WEB_STUDIO = "https://tools.basaraserver.ai.id/modstudio/"
const val PANDUAN = WEB_STUDIO + "panduan.html"
val LINKS = listOf(
    Triple("lightbulb", "Panduan Mod Studio", PANDUAN), Triple("house", "Beranda SB3Utage", SITE),
    Triple("disc-3", "Patcher ISO (Dolphin & Wii)", SITE + "patcher/"), Triple("folder-open", "Patcher Riivolution", SITE + "patcher/riivolution.html"),
    Triple("external-link", "Lapor masalah (Telegram)", "https://t.me/deoexp"), Triple("external-link", "GitHub Issues", "https://github.com/DeZer04/sb3utage-indo/issues"),
)
const val LATER_NOTE = "Menyusul di aplikasi ini: Gerakan, Edit bentuk, Kuas bobot, dan tekstur yang terlihat di Peta, Menu dan Cutscene. Semuanya sudah ada di Mod Studio versi web."

@Composable
fun StudioApp(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)).imePadding()) {
            AppBar(ui, a)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (ui.section) {
                    Section.START -> StartScreen(ui, a)
                    Section.CHARS -> CharsScreen(ui, a)
                    Section.MAKER -> MakerScreen(ui.maker, a.maker)
                    Section.ALLTEX -> AllTexScreen(ui, a)
                    Section.MOD -> ModScreen(ui, a)
                }
                Toasts(ui, a, Modifier.align(Alignment.BottomCenter))
                if (ui.busy != null && ui.section != Section.START) Veil(ui.busy!!)
            }
            StatusBar(ui, a)
            BottomNav(ui, a)
        }
        if (ui.drawerOpen) ChangesDrawer(ui, a)
        if (ui.helpOpen) HelpDialog(ui, a)
        if (ui.baseOpen) BaseDialog(ui, a)
        ui.confirm?.let { cf ->
            // a tap outside or Back closes it without choosing (only the two buttons act)
            AlertDialog(onDismissRequest = { ui.confirm = null }, title = { Text(cf.title) }, text = { Text(cf.text) },
                confirmButton = { TextButton({ ui.confirm = null; cf.onOk() }) { Text(cf.ok) } },
                dismissButton = { TextButton({ ui.confirm = null; cf.onCancel() }) { Text(cf.cancel) } })
        }
    }
}

@Composable
private fun AppBar(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(c.paper).padding(start = 14.dp, end = 4.dp).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        // "SB3Utage" over "Mod Studio" + Beta: two short lines fit a 360 dp phone next to the chip and the buttons
        Column(Modifier.weight(1f).padding(end = 6.dp)) {
            Text(androidx.compose.ui.text.buildAnnotatedString {
                pushStyle(androidx.compose.ui.text.SpanStyle(color = c.ink, fontWeight = FontWeight.Bold)); append("SB3"); pop()
                pushStyle(androidx.compose.ui.text.SpanStyle(color = c.crimson, fontWeight = FontWeight.Bold)); append("Utage"); pop()
            }, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 20.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Mod Studio", Modifier.weight(1f, fill = false), color = c.muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = 13.sp)
                Spacer(Modifier.width(4.dp))
                Box(Modifier.clip(RoundedCornerShape(5.dp)).background(c.crimsonWash).padding(horizontal = 4.dp)) {
                    Text("Beta", color = c.crimson, fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1, lineHeight = 12.sp)
                }
            }
        }
        // base chip "JP asli" / "JP + id 1.4.1" -> the base dialog
        Row(Modifier.clip(RoundedCornerShape(18.dp)).border(1.dp, c.line, RoundedCornerShape(18.dp)).clickable { ui.baseOpen = true }
            .heightIn(min = 36.dp).padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico("languages", Modifier.size(14.dp), c.muted); Text(" " + ui.baseLabel, fontSize = 12.sp, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 96.dp))
        }
        val themeIcon = when (ui.theme) { "light" -> "sun"; "dark" -> "moon"; else -> "monitor" }
        val themeLabel = when (ui.theme) { "light" -> "Tema: terang"; "dark" -> "Tema: gelap"; else -> "Tema: ikuti sistem" }
        IconBtn(themeIcon, "$themeLabel (ketuk untuk mengganti)") { a.cycleTheme() }
        IconBtn("circle-help", "Bantuan dan pintasan keyboard") { ui.helpOpen = true }
        Box {
            IconBtn("menu", "Menu situs: beranda, panduan, patcher, lapor masalah") { menu = true }
            DropdownMenu(menu, { menu = false }) {
                // the game chip of the web studio: the open game, and the way back to the start page to open another
                DropdownMenuItem(text = { Column { Txt("Game yang dibuka", size = 12.sp, muted = true); Txt(ui.gameName, bold = true) } }, onClick = {}, enabled = false,
                    leadingIcon = { Ico("disc-3") })
                if (ui.hasGame) DropdownMenuItem(text = { Text("Buka game lain") }, leadingIcon = { Ico("folder-open") }, onClick = { menu = false; a.go(Section.START) })
                HorizontalDivider()
                for ((ic, t, url) in LINKS) DropdownMenuItem(text = { Text(t) }, leadingIcon = { Ico(ic) }, onClick = { menu = false; a.openLink(url) })
            }
        }
    }
    HorizontalDivider(color = c.line)
}


@Composable
private fun StatusBar(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    Row(Modifier.fillMaxWidth().background(c.surface2).padding(start = 12.dp).heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        if (ui.busy != null) { CircularProgressIndicator(Modifier.size(14.dp), color = c.crimson, strokeWidth = 2.dp); Spacer(Modifier.width(6.dp)) }
        Text(ui.busy ?: ui.status, Modifier.weight(1f), color = if (ui.statusErr && ui.busy == null) c.crimson else c.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconBtn("undo-2", if (ui.canUndo) "Urungkan: ${ui.undoLabel}" else "Urungkan", ui.canUndo) { a.undo() }
        IconBtn("redo-2", if (ui.canRedo) "Ulangi: ${ui.redoLabel}" else "Ulangi", ui.canRedo) { a.redo() }
        Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { ui.drawerOpen = true }.heightIn(min = 48.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Ico("history", Modifier.size(16.dp), c.ink); Text(" Perubahan ", fontSize = 13.sp, color = c.ink); Badge(ui.changeCount)
        }
    }
}

@Composable
private fun BottomNav(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    HorizontalDivider(color = c.line)
    Row(Modifier.fillMaxWidth().background(c.paper).navigationBarsPadding().height(60.dp)) {
        for ((s, icon) in listOf(Section.CHARS to "user", Section.MAKER to "user-plus", Section.ALLTEX to "images", Section.MOD to "package")) {
            if (s == Section.MAKER && !ui.maker.shown) continue
            val on = ui.section == s
            Column(Modifier.weight(1f).fillMaxSize().selectable(on) { a.go(s) }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Box {
                    Ico(icon, Modifier.size(22.dp), if (on) c.crimson else c.muted)
                    // drawn beside the icon's top right corner without changing the icon's size (the labels stay aligned)
                    if (s == Section.MOD && ui.editFiles > 0) Box(Modifier.align(Alignment.TopEnd).size(0.dp)) {
                        Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).offset(x = (-7).dp, y = (-7).dp)) { Badge(ui.editFiles) }
                    }
                }
                Text(s.label, fontSize = 12.sp, color = if (on) c.crimson else c.muted, fontWeight = if (on) FontWeight.SemiBold else null)
            }
        }
    }
}

@Composable
private fun Veil(text: String) {
    val c = LocalStudio.current
    Box(Modifier.fillMaxSize().background(Color(0x55000000)).clickable(enabled = true, onClick = {}), contentAlignment = Alignment.Center) {
        Row(Modifier.clip(RoundedCornerShape(12.dp)).background(c.paper).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), color = c.crimson, strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Txt(text)
        }
    }
}

@Composable
private fun Toasts(ui: UiState, a: StudioActions, modifier: Modifier) {
    val c = LocalStudio.current
    Column(modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (t in ui.toasts.toList()) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (t.err) c.crimsonWash else c.paper).border(1.dp, if (t.err) c.crimson else c.line, RoundedCornerShape(10.dp))
                .padding(start = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Ico(if (t.err) "triangle-alert" else "circle-check", Modifier.size(16.dp), if (t.err) c.crimson else c.ok)
                Text(t.text, Modifier.weight(1f).padding(horizontal = 8.dp), fontSize = 13.sp, color = c.ink)
                if (t.action != null) TextButton({ a.dismissToast(t); t.run?.invoke() }) { Text(t.action, color = c.crimson) }
                IconBtn("x", "Tutup") { a.dismissToast(t) }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ Perubahan drawer
@Composable
fun ChangeList(ui: UiState, a: StudioActions, empty: String = "Belum ada perubahan. Edit tekstur, warna, senjata atau suara: semuanya masuk ke sini.") {
    val c = LocalStudio.current
    if (ui.changes.isEmpty()) { Txt(empty, size = 13.sp, muted = true); return }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (f in ui.changes) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).border(1.dp, c.line, RoundedCornerShape(10.dp)).background(c.paper).padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt(f.file, Modifier.weight(1f), bold = true, maxLines = if (f.sound != null) 2 else 1)
                    Ghost(if (f.sound != null) "Kembalikan asli" else "Kembalikan file", "rotate-ccw") { a.revert(f.path, null) }
                }
                for (r in f.rows) Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Txt(r.short, bold = true, size = 13.sp); Txt(r.note, size = 12.sp, mono = true, muted = true) }
                    IconBtn("rotate-ccw", "Kembalikan ${r.short}") { a.revert(f.path, r) }
                }
                if (f.rows.isEmpty()) Txt(f.sound ?: "diubah", size = 12.sp, mono = true, muted = true)
            }
        }
    }
}

@Composable
private fun ChangesDrawer(ui: UiState, a: StudioActions) =
    Dialog({ ui.drawerOpen = false }, DialogProperties(usePlatformDefaultWidth = false)) { DrawerContent(ui, a) }

/** the Perubahan drawer's content (also drawn alone by the screenshot tests) */
@Composable
fun DrawerContent(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    val fmt = remember { SimpleDateFormat("HH.mm", Locale("id", "ID")) }
    run {
        Column(Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().background(c.paper).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt("Perubahan", Modifier.weight(1f), bold = true, size = 18.sp)
                IconBtn("undo-2", "Urungkan", ui.canUndo) { a.undo() }
                IconBtn("redo-2", "Ulangi", ui.canRedo) { a.redo() }
                IconBtn("x", "Tutup") { ui.drawerOpen = false }
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt("Sekarang di mod", bold = true)
                ChangeList(ui, a)
                Row(verticalAlignment = Alignment.CenterVertically) { Txt("Riwayat", bold = true); Tip("Ketuk satu langkah untuk kembali ke keadaan itu. Ctrl+Z mengurungkan, Ctrl+Y mengulangi.") }
                for (it in ui.history) {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (it.now) c.crimsonWash else Color.Transparent)
                        .clickable { a.gotoHistory(it.n) }.heightIn(min = 48.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Txt(it.time?.let { t -> fmt.format(Date(t)) } ?: "·", Modifier.width(48.dp), size = 12.sp, mono = true, muted = true)
                        Txt(it.label, size = 13.sp, color = if (it.future) c.muted else c.ink)
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ dialogs
@Composable
private fun HelpDialog(ui: UiState, a: StudioActions) {
    AlertDialog(onDismissRequest = { ui.helpOpen = false }, confirmButton = { TextButton({ ui.helpOpen = false }) { Text("Tutup") } },
        title = { Text("Bantuan & pintasan") }, text = { HelpContent(a, ui.maker.shown) })
}

/** the help dialog's text (G1) */
@Composable
fun HelpContent(a: StudioActions, maker: Boolean = true) {
    run {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Txt("Alurnya sama di setiap bagian: pilih sesuatu, lihat detailnya, edit, hasilnya langsung terlihat, dan otomatis masuk ke mod. Ekspor di bagian Mod.", size = 13.sp, muted = true)
                Txt("Di tampilan 3D: satu jari memutar, cubit untuk zoom, dua jari menggeser, ketuk dua kali memusatkan kamera, ketuk sekali memilih bagian model.", size = 13.sp)
                Txt("Keyboard (bila tersambung)", bold = true, size = 13.sp)
                for ((k, d) in listOf("Ctrl + Z" to "Urungkan perubahan terakhir", "Ctrl + Y / Ctrl + Shift + Z" to "Ulangi", "Alt + 1…3" to "Karakter, Semua Tekstur, Mod"))
                    Row { Txt(k, Modifier.width(150.dp), size = 12.sp, mono = true); Txt(d, size = 12.sp) }
                Txt("Tanda (i) menjelaskan istilah: ketuk untuk membaca.", size = 13.sp, muted = true)
                Txt("Di bagian Model 3D: ketuk bagian model untuk melihat namanya di daftar. Saat memasang .glb, nyalakan \"Seret di tampilan 3D\" untuk menggesernya dengan jari.", size = 13.sp)
                Txt("Efek", bold = true, size = 13.sp)
                Txt("Buka tab Efek di Karakter: semua tebasan, api, cahaya dan debu karakter itu. Ganti warna semuanya sekaligus, atau ketuk satu efek untuk mengubah warna, ukuran dan lapisannya, mematikannya, atau menukarnya dengan efek lain, juga dari karakter lain.", size = 13.sp)
                Txt("Suara", bold = true, size = 13.sp)
                Txt("Buka tab Suara di Karakter: suara karakter yang sedang dibuka, musik, dan cutscene. Tombol putar untuk mendengar aslinya, ketuk namanya untuk menggantinya dengan file (MP3, OGG, WAV, M4A, FLAC) atau rekaman mikrofon. Geser garis di gambar suara untuk memilih bagian yang dipakai.", size = 13.sp)
                Txt("Panjang suara karakter dan cutscene selalu sama dengan aslinya; musik boleh lebih pendek atau lebih panjang. Satu menit musik menambah sekitar 2 MB, dan Mod Library menerima mod sampai 64 MB. Kalau mod musikmu mau dipakai bareng mod musik lain, centang \"Panjang dan titik ulang sama dengan lagu asli\".", size = 13.sp)
                Txt("Pakai suara dan lagu buatanmu sendiri, atau yang sudah diizinkan pemiliknya.", size = 13.sp, muted = true)
                Check("Tampilkan fitur beta \"Buat Karakter\"", maker) { a.maker.show(it) }
                Txt(LATER_NOTE, size = 13.sp, color = LocalStudio.current.warn)
                Buttons { Quiet("Buka versi web", "external-link") { a.openLink(WEB_STUDIO) }; Quiet("Panduan lengkap", "lightbulb") { a.openLink(PANDUAN) }; Quiet("Lapor masalah", "external-link") { a.openLink("https://t.me/deoexp") } }
                Txt("Memakai meshoptimizer (MIT), Zstandard (BSD), fflate (MIT) dan ikon Lucide (ISC). Teks lisensinya ada di dalam APK, folder assets/licenses.", size = 11.sp, muted = true)
            }
    }
}

@Composable
private fun BaseDialog(ui: UiState, a: StudioActions) {
    AlertDialog(onDismissRequest = { ui.baseOpen = false }, confirmButton = { TextButton({ ui.baseOpen = false }) { Text("Tutup") } },
        title = { Text("Base game") }, text = { BaseContent(ui, a) })
}

/** the base dialog's content (B1) */
@Composable
fun BaseContent(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    run {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Txt("Mod dibuat dari disc Jepang asli. Kalau kamu main dengan patch terjemahan, pilih file .patch-nya: nama tekstur HD cocok, dan zip Dolphin membawa terjemahannya.", size = 13.sp, muted = true)
                for ((on, title, sub) in listOf(Triple(false, "JP asli", "Disc Jepang tanpa patch."), Triple(true, "JP + patch terjemahan", ui.basePatchLabel))) {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).selectable(ui.baseUsePatch == on) { a.setBaseUsePatch(on) }.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(ui.baseUsePatch == on, { a.setBaseUsePatch(on) }, colors = RadioButtonDefaults.colors(selectedColor = c.crimson))
                        Column { Txt(title, bold = true); Txt(sub, size = 12.sp, muted = true) }
                    }
                }
                Quiet("Pilih .patch", "file-plus") { a.pickPatch() }
            }
    }
}
