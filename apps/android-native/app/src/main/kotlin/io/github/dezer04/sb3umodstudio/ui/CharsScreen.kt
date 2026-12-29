// Karakter on a phone (index.html #studio, phone layout): the 3D view with its toolbar on top, the panel below with the
// tabs Karakter (the list), Tekstur (the model's textures and the tools), Senjata (weapon swap), Model 3D, Efek and Suara. The handle
// switches it between small, half and full.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dezer04.sb3umodstudio.core.studio.Region

/** the 3D view's host: the app puts the GL surface here; null in previews and screenshot tests (a placeholder is drawn) */
val LocalViewer = compositionLocalOf<(@Composable (Modifier) -> Unit)?> { null }

@Composable
fun CharsScreen(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxSize()) {
        // the 3D view stays attached when the panel is full (1 dp high): its GL context and model survive
        val full = ui.sheet == "full"
        Column(Modifier.then(if (full) Modifier.height(1.dp) else Modifier.weight(if (ui.sheet == "peek") 1f else 0.85f)).fillMaxWidth()) {
            Stage(ui, Modifier.weight(1f).fillMaxWidth())
            if (!full) Toolbar(ui, a)
        }
        Column(Modifier.then(if (ui.sheet == "peek") Modifier.height(132.dp) else Modifier.weight(1f)).fillMaxWidth().background(c.paper)) {
            // the sheet handle
            Box(Modifier.fillMaxWidth().clickable { a.cycleSheet() }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(44.dp, 5.dp).clip(RoundedCornerShape(3.dp)).background(c.line))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for ((t, label, icon) in listOf(Triple("chars", "Karakter", "users"), Triple("tex", "Tekstur", "palette"), Triple("wep", "Senjata", "sword"), Triple("m3d", "Model 3D", "box"), Triple("efek", "Efek", "wand-sparkles"), Triple("suara", "Suara", "volume-2"))) {
                    val on = ui.panelTab == t
                    // the icon over the word: six tabs fit a 360 dp phone
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(if (on) c.crimsonWash else Color.Transparent).selectable(on, role = Role.Tab) { a.showTab(t) }
                        .heightIn(min = 50.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                        Ico(icon, Modifier.size(18.dp), if (on) c.crimson else c.muted); Text(label, color = if (on) c.crimson else c.ink, fontSize = 12.sp,
                            fontWeight = if (on) FontWeight.SemiBold else null, maxLines = 1, softWrap = false, lineHeight = 15.sp)
                    }
                }
            }
            HorizontalDivider(color = c.line, modifier = Modifier.padding(top = 4.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (ui.panelTab) {
                    "chars" -> CharList(ui, a)
                    "tex" -> TexPanel(ui, a)
                    "m3d" -> Model3dPanel(ui, a)
                    "efek" -> EfekPanel(ui.fx, a.effects)
                    "suara" -> SuaraPanel(ui, a)
                    else -> WeaponPanel(ui, a)
                }
            }
        }
    }
}

@Composable
private fun Stage(ui: UiState, modifier: Modifier) {
    val c = LocalStudio.current
    Box(modifier.background(Brush.radialGradient(listOf(c.stage2, c.stage)))) {
        val host = LocalViewer.current
        if (host != null) host(Modifier.fillMaxSize())
        ui.viewMsg?.let { m ->
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Ico("user", Modifier.size(40.dp), c.onStageMuted); Spacer(Modifier.height(8.dp)); Text(m, color = c.onStageMuted, fontSize = 14.sp)
            }
        }
        val hint = if (ui.panelTab == "tex" && ui.tex != null && ui.region != Region.ALL) ui.region.hint
            else if (ui.panelTab == "m3d" && ui.imp != null && ui.impDrag) when (ui.impMode) { "move" -> "Seret untuk menggeser"; "turn" -> "Seret untuk memutar"; else -> "Seret ke atas atau ke bawah: skala" }
            else if (ui.panelTab == "m3d" && ui.light != null) "Ketuk bagian yang mau diringankan" else null
        if (hint != null) {
            Text(hint, Modifier.align(Alignment.TopCenter).padding(8.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xCC000000))
                .padding(horizontal = 10.dp, vertical = 4.dp), color = c.highlight, fontSize = 12.sp)
        }
        if (ui.wepInfo.isNotEmpty()) Text(ui.wepInfo, Modifier.align(Alignment.BottomStart).padding(6.dp), color = c.onStageMuted, fontSize = 11.sp, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Toolbar(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    var more by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(c.stage).padding(horizontal = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ui.modelLabel, Modifier.padding(start = 8.dp).width(90.dp), color = c.onStage, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // Gerakan
            var open by remember { mutableStateOf(false) }
            Box(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x33FFFFFF)).clickable(ui.motionGroups.isNotEmpty()) { open = true }
                    .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(ui.motionLabel, Modifier.weight(1f), color = c.onStage, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Ico("chevron-down", Modifier.size(14.dp), c.onStageMuted)
                }
                DropdownMenu(open, { open = false }, Modifier.heightIn(max = 420.dp)) {
                    DropdownMenuItem(text = { Text("Pose diam") }, onClick = { open = false; a.selectMotion("") })
                    for (g in ui.motionGroups) {
                        DropdownMenuItem(text = { Text(g.label, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = c.muted) }, onClick = {}, enabled = false)
                        for ((k, l) in g.items) DropdownMenuItem(text = { Text(l, color = if (k == ui.motionKey) c.crimson else c.ink) }, onClick = { open = false; a.selectMotion(k) })
                    }
                }
            }
            IconBtn(if (ui.playing) "pause" else "play", if (ui.playing) "Jeda (Spasi)" else "Putar (Spasi)", ui.motionKey.isNotEmpty(), c.onStage) { a.setPlaying(!ui.playing) }
            IconBtn("crosshair", "Pusatkan kamera (F)", tint = c.onStage) { a.fitCamera() }
            Box {
                IconBtn("settings-2", "Opsi tampilan lain", tint = c.onStage) { more = true }
                DropdownMenu(more, { more = false }) {
                    Column(Modifier.padding(horizontal = 12.dp).width(260.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Select("Senjata di tangan", listOf("" to "Tanpa senjata") + ui.weaponChoices, ui.weaponSel, enabled = ui.weaponChoices.isNotEmpty()) { a.selectWeapons(it) }
                        Select("Mode tampilan", listOf(0 to "Lengkap", 1 to "Tanpa cahaya", 2 to "Tekstur saja", 3 to "Normal"), ui.debugMode) { a.setDebug(it) }
                        Check("Tulang", ui.bones) { a.setBones(it) }
                    }
                }
            }
        }
        Slider(ui.frame, { a.seek(it) }, valueRange = 0f..maxOf(1f, ui.frames), enabled = ui.motionKey.isNotEmpty(), modifier = Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 8.dp),
            colors = SliderDefaults.colors(thumbColor = c.highlight, activeTrackColor = c.highlight, inactiveTrackColor = Color(0x55FFFFFF)))
    }
}

// ------------------------------------------------------------------------------------------------ Karakter tab
@Composable
private fun CharList(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt("Karakter ", bold = true); Txt(ui.chars.size.toString(), size = 12.sp, muted = true)
            Spacer(Modifier.width(10.dp))
            Field("", ui.charFilter, "Cari karakter…", modifier = Modifier.weight(1f)) { a.setCharFilter(it) }
        }
        val q = ui.charFilter.trim().lowercase()
        val list = ui.chars.filter { q.isEmpty() || it.name.lowercase().contains(q) || it.pl.contains(q) }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            items(list, key = { it.pl }) { ch ->
                val open = ch.pl in ui.openChars
                Column(Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(10.dp)).background(if (open) c.surface2 else Color.Transparent)) {
                    Row(Modifier.fillMaxWidth().clickable { a.toggleChar(ch.pl) }.heightIn(min = 48.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(ch.id, color = c.muted, fontSize = 12.sp, modifier = Modifier.width(28.dp))
                        Txt(ch.name, Modifier.weight(1f))
                        Ico(if (open) "chevron-down" else "chevron-right", Modifier.size(16.dp), c.muted)
                    }
                    if (open) Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp)) {
                        val gs = ui.groups[ch.pl]
                        val err = ui.groupErr[ch.pl]
                        when {
                            err != null -> Txt(err, size = 13.sp, color = c.crimson)
                            gs == null -> Txt("Membaca…", size = 13.sp, muted = true)
                            else -> for (g in gs) {
                                Txt(g.title, Modifier.padding(top = 6.dp, bottom = 2.dp), size = 12.sp, bold = true, muted = true)
                                for (m in g.models) {
                                    val on = ui.model?.path == m.path && ui.model?.rmd == m.rmd
                                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (on) c.crimsonWash else Color.Transparent)
                                        .clickable { a.openModel(m) }.heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        val plain = m.plain
                                        Txt(plain ?: m.label, Modifier.weight(1f), size = 14.sp, color = if (on) c.crimson else c.ink)
                                        if (plain != null) Txt(m.label, Modifier.padding(end = 8.dp), size = 11.sp, muted = true)
                                        if (m.path in ui.editedPaths) Text("● ", color = c.crimson, fontSize = 12.sp)
                                        Txt(m.file(ch.pl), size = 11.sp, muted = true)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ Tekstur tab
@Composable
private fun TexPanel(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (ui.texRefs.isEmpty()) { Txt("Tekstur model yang dibuka tampil di sini.", size = 13.sp, muted = true); return@Column }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(ui.texRefs, key = { it.name }) { r ->
                val on = ui.tex?.name == r.name
                Column(Modifier.width(88.dp).clip(RoundedCornerShape(8.dp)).border(if (on) 2.dp else 1.dp, if (on) c.crimson else c.line, RoundedCornerShape(8.dp))
                    .clickable(r.found) { a.selectTex(r.name) }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(76.dp).background(c.surface2), contentAlignment = Alignment.Center) {
                        r.thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.Low) }
                        // "●": this texture is in the mod
                        if (r.edited) Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(10.dp).clip(RoundedCornerShape(5.dp)).background(c.crimson)
                            .border(1.dp, c.paper, RoundedCornerShape(5.dp)))
                    }
                    Text(r.name, fontSize = 10.sp, color = if (r.edited) c.crimson else c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 12.sp)
                    if (!r.found) Text("tidak ditemukan", fontSize = 9.sp, color = c.muted)
                }
            }
        }
        val t = ui.tex ?: run { Txt("Ketuk tekstur, atau ketuk bagian model untuk memilih teksturnya.", size = 13.sp, muted = true); return@Column }
        Column {
            Txt(t.name, bold = true)
            Txt(t.header, size = 11.sp, mono = true, muted = true)
        }
        Buttons {
            Quiet("Ekspor PNG", "image-down") { a.exportTexPng() }
            Quiet("Impor PNG", "image-up") { a.importTexPng() }
            Quiet("Kembalikan", "rotate-ccw") { a.revertTex() }
            Ghost("Buka di Semua Tekstur", "images") { a.texInAllTex() }
        }
        Box2("Ubah warna", "Geser hue, saturasi dan kecerahan. Hasilnya langsung terlihat di model; tekan Terapkan untuk memasukkannya ke mod.") {
            Select("Bagian", Region.values().map { it to it.label }, ui.region) { a.setRegion(it) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("Pulau UV", size = 12.sp, muted = true); Tip("Pulau UV = satu potongan tekstur yang tersambung, misalnya satu lengan baju. Ketuk beberapa di model untuk memilih; ketuk lagi untuk melepas.")
                Txt(" · Material", size = 12.sp, muted = true); Tip("Material = satu bagian model yang digambar sekaligus (misalnya kain, kulit, logam).")
            }
            if (ui.regionInfo.isNotEmpty()) Txt(ui.regionInfo, size = 13.sp)
            val r = ui.recolour
            SliderRow("Hue", r.hue, -180..180, "${r.hue}°") { a.setRecolour(r.copy(hue = it)) }
            Check("Warnai satu hue", r.colorize) { a.setRecolour(r.copy(colorize = it)) }
            SliderRow("Saturasi", r.sat, 0..200, "${r.sat}%") { a.setRecolour(r.copy(sat = it)) }
            SliderRow("Kecerahan", r.v, 0..200, "${r.v}%") { a.setRecolour(r.copy(v = it)) }
            if (ui.region == Region.COLOUR) SliderRow("Toleransi warna", ui.tol, 4..60, "${ui.tol}°") { a.setTol(it) }
            Buttons { Primary("Terapkan", "check", small = true) { a.applyRecolour() }; Ghost("Batal") { a.resetRecolour() } }
        }
        Box2("Ukuran & tekstur baru", "Tekstur lebih besar = lebih tajam, tapi Wii asli punya memori terbatas. Tekstur sendiri untuk satu bagian membuat bagian itu bisa dicat terpisah.") {
            val sel = ui.resSel ?: (t.w to t.h)
            Select("Ukuran tekstur ini", t.sizes.map { it to "${it.first}×${it.second}" }, sel) { a.setResSel(it) }
            if (ui.resInfo.isNotEmpty()) Txt(ui.resInfo, size = 12.sp, muted = true)
            Quiet("Ubah ukuran") { a.applyResize() }
            HorizontalDivider(color = c.line)
            Txt("Tekstur sendiri untuk satu bagian: pilih \"Material yang dipilih\" atau \"Pulau UV\", ketuk bagian di model, lalu Pisahkan. Bagian lain tetap memakai tekstur ini.", size = 12.sp, muted = true)
            Select("Ukuran tekstur baru", listOf(256, 512, 1024).map { it to it.toString() }, ui.splitSize) { a.setSplit(it, ui.splitFill) }
            Check("Rentangkan UV bagian itu ke seluruh tekstur baru", ui.splitFill) { a.setSplit(ui.splitSize, it) }
            Buttons {
                Quiet(if (ui.region == Region.ISLAND) "Pisahkan pulau UV" else "Pisahkan bagian", "scissors") { a.split() }
                Quiet("Panduan UV (PNG)") { a.uvGuide() }
            }
            if (ui.splitInfo.isNotEmpty()) Txt(ui.splitInfo, size = 12.sp)
        }
    }
}

// ------------------------------------------------------------------------------------------------ Senjata tab
@Composable
private fun WeaponPanel(ui: UiState, a: StudioActions) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Txt("Pasang model senjata dari set lain ke slot senjata. Slot tetap memakai nama file dan model yang dicari game; tekstur ikut dipindah.", size = 13.sp, muted = true)
        if (ui.wepSlots.isEmpty() && ui.wepReport.isEmpty()) { Txt("Pilih karakter dulu di tab Karakter.", size = 13.sp, muted = true); return@Column }
        Select("Kostum", listOf(1 to "Kostum 1", 2 to "Kostum 2"), ui.wepCostume) { a.setWepCostume(it) }
        Select("Ambil dari set", ui.wepSlots, ui.wepSrc) { a.setWepSrc(it) }
        Select("Pasang di slot", ui.wepSlots, ui.wepDst) { a.setWepDst(it) }
        Buttons { Quiet("Cek") { a.wepCheck() }; Primary("Tukar", "swords", small = true) { a.wepApply() } }
        Report(ui.wepReport)
    }
}
