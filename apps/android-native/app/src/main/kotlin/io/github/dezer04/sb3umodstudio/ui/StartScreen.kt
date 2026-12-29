// The start page (index.html #start): open the player's own disc image or extracted folder, "Buka lagi", the reading
// progress and the validation / dump messages, the beta notes and cards, the privacy line and the site links.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun StartScreen(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Beta · aplikasi Android, berjalan tanpa internet", color = c.crimson, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text(buildAnnotatedString {
            append("Mod Studio ")
            withStyle(SpanStyle(color = c.crimson, fontStyle = FontStyle.Italic)) { append("Utage") }
        }, color = c.ink, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Txt("Lihat karakter dan semua tekstur Sengoku BASARA 3 Utage, ubah warna atau ganti tekstur, pasang model 3D dari Blender, tukar senjata, ganti suara dan musik, lalu ekspor paket .sb3umod untuk aplikasi SB3Utage atau Dolphin.", muted = true, size = 15.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Ghost("Baru pertama kali? Baca panduannya", "lightbulb") { a.openLink(PANDUAN) }
        }
        Txt("Butuh file game Jepang (S3HJ08) milikmu.", size = 13.sp, muted = true)

        // the "drop zone"
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.5.dp, c.line, RoundedCornerShape(14.dp)).background(c.paper).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Ico("folder-open", Modifier.size(36.dp), c.crimson)
            Txt("Buka file game milikmu", bold = true, size = 18.sp)
            Txt("RVZ, ISO, WBFS, atau folder hasil Extract dari Dolphin. File dibaca langsung dari penyimpanan HP.", muted = true, size = 13.sp)
            Primary("Pilih file RVZ/ISO", "disc-3", modifier = Modifier.fillMaxWidth(), enabled = ui.startProgress == null) { a.pickDisc() }
            Quiet("Pilih folder", "folder-open", small = false, modifier = Modifier.fillMaxWidth(), enabled = ui.startProgress == null) { a.pickFolder() }
            ui.reopenName?.let { n -> Ghost("Buka lagi: $n", "history", enabled = ui.startProgress == null) { a.reopen() } }
            ui.startProgress?.let { p ->
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.crimson, trackColor = c.line)
                Txt(p, size = 13.sp, muted = true)
            }
            if (ui.startMsg.isNotEmpty()) Txt(ui.startMsg, size = 13.sp, color = if (ui.startErr) c.crimson else c.ok)
        }

        // beta notes
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.crimsonWash).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Ico("info", Modifier.size(18.dp), c.crimson); Txt("  Masih Beta: yang sudah bisa dipakai", bold = true) }
            Txt("• Paket .sb3umod bisa dipasang di aplikasi SB3Utage mulai versi 1.0.8.1.", size = 13.sp)
            Txt("• Zip Tes di Dolphin (Riivolution) untuk Dolphin dan Wii, yang juga bisa disalin ke folder SB3Utage/Riivolution di HP.", size = 13.sp)
            Txt("• Paket tekstur HD: untuk folder Load/Textures di Dolphin, atau di SB3Utage lewat Pengaturan › Tekstur.", size = 13.sp)
            Txt("• $LATER_NOTE", size = 13.sp, color = c.warn)
            Quiet("Buka versi web", "external-link") { a.openLink(WEB_STUDIO) }
        }
        Card("Warna & tekstur", "palette", "Ubah warna per bagian model, atau ekspor tekstur ke PNG, edit di aplikasi gambar, lalu impor lagi.", Modifier.fillMaxWidth())
        Card("Model 3D", "box", "Aksesori baru atau pengganti satu bagian dari file .glb (Blender), dan Ringankan untuk model yang terlalu berat.", Modifier.fillMaxWidth())
        Card("Tukar senjata", "swords", "Pasang model senjata dari set lain ke slot senjata karakter; teksturnya ikut dipindah.", Modifier.fillMaxWidth())
        Card("Efek jurus", "wand-sparkles", "Ganti warna tebasan, api dan cahaya, ubah ukurannya, matikan, atau tukar dengan efek karakter lain.", Modifier.fillMaxWidth())
        Card("Suara & musik", "volume-2", "Dengarkan suara karakter, musik dan cutscene, lalu ganti dengan file atau rekamanmu sendiri.", Modifier.fillMaxWidth())
        Card("Ekspor mod", "package", "Diperiksa dulu supaya tidak membuat game crash, lalu jadi paket .sb3umod untuk aplikasi SB3Utage dan Library Mod, zip untuk Dolphin, atau paket tekstur HD.", Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.Top) {
            Ico("shield-check", Modifier.size(16.dp).padding(top = 2.dp), c.ok)
            Txt("  File game tidak diunggah ke mana pun. Paket mod hanya berisi selisih dari disc asli, jadi aman dibagikan.", size = 13.sp, muted = true)
        }
        Buttons {
            Primary("Baca panduan", "lightbulb", small = true) { a.openLink(PANDUAN) }
            Quiet("Beranda", "house") { a.openLink(SITE) }
            Quiet("Patcher", "disc-3") { a.openLink(SITE + "patcher/") }
            Quiet("Lapor masalah", "external-link") { a.openLink("https://t.me/deoexp") }
        }
    }
}
