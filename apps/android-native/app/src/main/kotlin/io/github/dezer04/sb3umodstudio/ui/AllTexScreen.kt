// Semua Tekstur on a phone (index.html #allTex): search and filters, the grid with thumbnails decoded while visible
// (pages of 120), and a texture's detail as a full-screen sheet: info, Dolphin name, copies, zoom, PNG out / in,
// revert, recolour (whole texture, or colours near the tapped one).
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import io.github.dezer04.sb3umodstudio.core.studio.AllTex

@Composable
fun AllTexScreen(ui: UiState, a: StudioActions) {
    val c = LocalStudio.current
    val f = ui.atFilter
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().background(c.paper).padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ui.atBack) Ghost("← Karakter") { a.atBackToChars() }
                Field("", f.q, "Cari nama tekstur atau ARC…", modifier = Modifier.weight(1f)) { a.setAtFilter(f.copy(q = it)) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                Select(null, listOf(-1 to "Semua kategori") + ui.atCats, f.cat, Modifier.width(190.dp)) { a.setAtFilter(f.copy(cat = it, group = "")) }
                if (f.cat >= 0) Select(null, listOf("" to "Semua kelompok") + ui.atGroups.map { it.first to "${it.first} (${it.second})" }, f.group, Modifier.width(170.dp)) { a.setAtFilter(f.copy(group = it)) }
                Select(null, listOf("" to "Semua folder (${AllTex.num(ui.atTotal)})") + ui.atFolders.map { it.first to "${it.first} (${AllTex.num(it.second)})" }, f.folder, Modifier.width(180.dp)) {
                    a.setAtFilter(f.copy(folder = it)) }
                Select(null, AllTex.SIZES, f.size, Modifier.width(150.dp)) { a.setAtFilter(f.copy(size = it)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Check("Satu per nama", f.unique, tip = "Banyak tekstur ada di beberapa ARC sekaligus. Dengan ini tiap nama tampil sekali; salinannya ada di detail.") { a.setAtFilter(f.copy(unique = it)) }
                Txt("${ui.atCount} · ${AllTex.num(ui.atRows.size)} cocok", Modifier.weight(1f), size = 11.sp, muted = true, maxLines = 2)
            }
        }
        HorizontalDivider(color = c.line)
        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val n = minOf(ui.atShown, ui.atRows.size)
            items(n, key = { ui.atRows[it] }) { k ->
                val i = ui.atRows[k]
                // decoded while visible; a fast scroll drops the ones that left the screen before their turn
                DisposableEffect(i) { a.atNeedThumb(i); onDispose { a.atDropThumb(i) } }
                val on = ui.atDetail?.i == i; val edited = i in ui.atEdited
                Column(Modifier.clip(RoundedCornerShape(8.dp)).border(if (on || edited) 2.dp else 1.dp, if (on) c.crimson else if (edited) c.gold else c.line, RoundedCornerShape(8.dp))
                    .background(c.paper).clickable { a.atSelect(i) }.padding(4.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).background(c.surface2), contentAlignment = Alignment.Center) {
                        ui.atThumbs[i]?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.Low) }
                    }
                    val nm = ui.atNames[i]
                    Text(nm?.first ?: "", fontSize = 11.sp, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(nm?.second ?: "", fontSize = 9.sp, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (ui.atShown < ui.atRows.size) item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) { Quiet("Tampilkan lebih banyak") { a.atMore() } }
            }
        }
    }
    ui.atDetail?.let { d -> Detail(ui, a, d) }
}

@Composable
private fun Detail(ui: UiState, a: StudioActions, d: AllTexDetailUi) =
    Dialog({ a.atClose() }, DialogProperties(usePlatformDefaultWidth = false)) { DetailContent(ui, a, d) }

/** a texture's detail (also drawn alone by the screenshot tests) */
@Composable
fun DetailContent(ui: UiState, a: StudioActions, d: AllTexDetailUi) {
    val c = LocalStudio.current
    run {
        Column(Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().background(c.paper).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(d.name, Modifier.weight(1f), bold = true, size = 17.sp, maxLines = 1)
                IconBtn("x", "Tutup detail") { a.atClose() }
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Txt(d.info, size = 13.sp)
                Txt(d.arc, size = 11.sp, mono = true, muted = true)
                Txt("Dolphin: ${d.dolphin}.png", size = 11.sp, mono = true, muted = true)
                d.edited?.let { Txt(it, size = 13.sp, bold = true, color = c.crimson) }
                // the picture: tap to pick a colour
                val img = d.image
                val hs = rememberScrollState()
                val fit = ui.atZoom == "fit"
                // Pas: the whole picture in the width and at most 420 dp high; 1x / 2x / 4x: texture pixels, scrolled sideways
                BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.stage)) {
                    val fitK = minOf((maxWidth.value - 12f) / d.w, 420f / d.h)
                    Box(Modifier.fillMaxWidth().then(if (fit) Modifier else Modifier.horizontalScroll(hs)).padding(6.dp), contentAlignment = Alignment.Center) {
                        if (img != null) {
                            val dens = LocalDensity.current
                            val mod = if (fit) Modifier.size((d.w * fitK).dp, (d.h * fitK).dp)
                                else with(dens) { val z = ui.atZoom.toInt(); Modifier.size((d.w * z).toDp(), (d.h * z).toDp()) }
                            Image(img, "Pratinjau tekstur: ketuk untuk memilih warna", mod.pointerInput(d.i) {
                                detectTapGestures { p -> a.atTap(p.x / size.width, p.y / size.height) }
                            }, contentScale = ContentScale.FillBounds, filterQuality = if (fit && fitK < 1f) FilterQuality.Low else FilterQuality.None)
                        }
                    }
                }
                Select("Zoom", listOf("fit" to "Pas", "1" to "1×", "2" to "2×", "4" to "4×"), ui.atZoom) { a.atSetZoom(it) }
                Txt(d.copies, size = 12.sp, muted = true)
                if (d.hasCopies) Ghost("Periksa isi") { a.atCheckCopies() }
                Buttons {
                    Quiet("Ekspor PNG", "image-down") { a.atExport() }
                    Quiet("Impor PNG", "image-up") { a.atImport() }
                    Quiet("Kembalikan", "rotate-ccw") { a.atRevert() }
                }
                Box2("Ubah warna", "Ketuk gambar untuk mengubah warna yang mirip saja; tanpa ketukan, seluruh tekstur.") {
                    Txt(ui.atPickInfo, size = 12.sp, muted = true)
                    val r = ui.atRecolour
                    SliderRow("Hue", r.hue, -180..180, "${r.hue}°") { a.atSetRecolour(r.copy(hue = it), ui.atTol) }
                    Check("Warnai satu hue", r.colorize) { a.atSetRecolour(r.copy(colorize = it), ui.atTol) }
                    SliderRow("Saturasi", r.sat, 0..200, "${r.sat}%") { a.atSetRecolour(r.copy(sat = it), ui.atTol) }
                    SliderRow("Kecerahan", r.v, 0..200, "${r.v}%") { a.atSetRecolour(r.copy(v = it), ui.atTol) }
                    SliderRow("Toleransi warna", ui.atTol, 4..60, "${ui.atTol}°") { a.atSetRecolour(r, it) }
                    Buttons { Primary("Terapkan", "check", small = true) { a.atApply() }; Ghost("Batal") { a.atReset() } }
                }
            }
        }
    }
}

