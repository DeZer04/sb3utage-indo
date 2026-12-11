package io.github.dezer04.sb3umodstudio

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import io.github.dezer04.sb3umodstudio.core.studio.ChangeFile
import io.github.dezer04.sb3umodstudio.core.studio.ChangeRow
import io.github.dezer04.sb3umodstudio.core.studio.CharEntry
import io.github.dezer04.sb3umodstudio.core.studio.Chars
import io.github.dezer04.sb3umodstudio.core.studio.History
import io.github.dezer04.sb3umodstudio.core.studio.ModForm
import io.github.dezer04.sb3umodstudio.core.studio.ModelEntry
import io.github.dezer04.sb3umodstudio.core.studio.ModelGroup
import io.github.dezer04.sb3umodstudio.core.studio.Recolour
import io.github.dezer04.sb3umodstudio.core.studio.Region
import io.github.dezer04.sb3umodstudio.ui.AllTexDetailUi
import io.github.dezer04.sb3umodstudio.ui.BaseContent
import io.github.dezer04.sb3umodstudio.ui.DetailContent
import io.github.dezer04.sb3umodstudio.ui.DrawerContent
import io.github.dezer04.sb3umodstudio.ui.HelpContent
import io.github.dezer04.sb3umodstudio.ui.LocalStudio
import io.github.dezer04.sb3umodstudio.ui.MotionGroupUi
import io.github.dezer04.sb3umodstudio.ui.ReportLine
import io.github.dezer04.sb3umodstudio.ui.Section
import io.github.dezer04.sb3umodstudio.ui.StudioActions
import io.github.dezer04.sb3umodstudio.ui.StudioApp
import io.github.dezer04.sb3umodstudio.ui.StudioTheme
import io.github.dezer04.sb3umodstudio.ui.TexRefUi
import io.github.dezer04.sb3umodstudio.ui.TexSelUi
import io.github.dezer04.sb3umodstudio.ui.UiState
import org.junit.Rule
import org.junit.Test

/**
 * Screenshots of every screen of the 1.0.0-beta app on the JVM (Paparazzi / layoutlib), light and dark, phone width
 * (Pixel 5: 393 dp). The state is filled by hand (no game files, no GL: the 3D view is the stage backdrop).
 * Record: gradle :app:recordPaparazziDebug (PNGs in app/src/test/snapshots/images); verify: :app:verifyPaparazziDebug.
 */
open class ScreensTest {
    protected open val device: DeviceConfig get() = DeviceConfig.PIXEL_5
    @get:Rule val paparazzi by lazy { Paparazzi(deviceConfig = device, maxPercentDifference = 0.5) }
    protected val none = object : StudioActions {}

    protected fun shot(name: String, ui: () -> UiState, content: @Composable (UiState) -> Unit = { StudioApp(it, none) }) {
        for (theme in listOf("light", "dark")) {
            val state = ui()
            paparazzi.snapshot("$name-$theme") { StudioTheme(theme) { content(state) } }
        }
    }
    private fun panel(content: @Composable () -> Unit): @Composable (UiState) -> Unit = {
        Box(Modifier.fillMaxSize().background(LocalStudio.current.bg).padding(16.dp)) { content() }
    }

    // ---------------------------------------------------------------------------------------------- fixtures
    protected fun picture(w: Int, h: Int, seed: Int): ImageBitmap {
        val px = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val r = (x * 255 / w + seed * 40) and 255; val g = (y * 255 / h + seed * 70) and 255; val b = ((x xor y) * 4 + seed * 90) and 255
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    protected fun withGame(section: Section) = UiState().apply {
        this.section = section; hasGame = true; gameName = "Dump asli S3HJ08 (Jepang)"; gameDetail = "Sengoku Basara 3 - Utage (Japan).rvz"
        status = "Game dibuka: Dump asli S3HJ08 (Jepang)."
        chars = Chars.NAMES.mapIndexed { i, n -> CharEntry("pl" + i.toString().padStart(3, '0'), n) }
        changes = listOf(
            ChangeFile("nativeWii/rom/player/pl000/pl000_model.arc", "pl000_model.arc", listOf(ChangeRow("k1", "model\\game\\pl000\\pl000_body_BM", 0x241f5deb, "pl000_body_BM: warna: hue 40°, sat 120%, terang 90%"))),
            ChangeFile("nativeWii/rom/player/pl008/pl008_wep01.arc", "pl008_wep01.arc", listOf(
                ChangeRow("k2", "model\\game\\pl008\\wp008_03_BM", 0x241f5deb, "tukar senjata: pl008_wep00.arc → pl008_wep01.arc"),
                ChangeRow("k3", "model\\game\\pl008\\wp008_03", 0x58a15856, "tukar senjata: pl008_wep00.arc → pl008_wep01.arc"))),
        )
        editFiles = 2; changeCount = 3; canUndo = true; undoLabel = "Tukar senjata: pl008_wep00.arc → pl008_wep01.arc"
        history = listOf(History.Item(2, "Tukar senjata: pl008_wep00.arc → pl008_wep01.arc", 1765090800000L, false, true),
            History.Item(1, "pl000_body_BM: warna: hue 40°, sat 120%, terang 90%", 1765090500000L, false, false), History.Item(0, "Awal (game asli)", null, false, false))
    }
    protected fun chars(tab: String) = withGame(Section.CHARS).apply {
        panelTab = tab
        openChars.add("pl000")
        val dir = "nativeWii/rom/player/pl000/pl000"
        groups["pl000"] = listOf(
            ModelGroup("Kostum 1", listOf(ModelEntry("${dir}_model.arc", "model\\game\\pl000\\pl000"))),
            ModelGroup("Kostum 2", listOf(ModelEntry("${dir}_model_2p.arc", "model\\game\\pl000\\pl000_2p"))),
            ModelGroup("Senjata kostum 1", (0..2).map { ModelEntry("${dir}_wep0$it.arc", "model\\game\\pl000\\wp000_0$it") }),
            ModelGroup("Senjata bawaan", listOf(ModelEntry("${dir}_def.arc", "model\\game\\pl000\\wp000_20"))))
        editedPaths = setOf("${dir}_model.arc")
        model = ModelEntry("${dir}_model.arc", "model\\game\\pl000\\pl000"); modelLabel = "pl000"; viewMsg = null
        motionGroups = listOf(MotionGroupUi("Pertempuran · pl000", listOf("0:0" to "Siaga · 80 f · berulang", "0:1" to "Gerak #1 · 31 f")))
        motionKey = "0:0"; motionLabel = "Siaga · 80 f · berulang"; playing = true; frame = 20f; frames = 79f
        weaponChoices = listOf("${dir}_wep00.arc" to "Senjata set 0", "${dir}_def.arc" to "Senjata bawaan (def)"); weaponSel = "${dir}_wep00.arc"
        wepInfo = "wp000_00 → wep_j050, wep_j051"
        texRefs = listOf(TexRefUi("pl000_body_BM", true, picture(64, 64, 1), true), TexRefUi("pl000_body_MM", true, picture(64, 64, 2), false),
            TexRefUi("pl000_face_BM", true, picture(64, 64, 3), false), TexRefUi("pl000_hair_EM", false, null, false))
        if (tab == "tex") {
            tex = TexSelUi("pl000_body_BM", "512×512 CMPR · 10 mip · pl000_model.arc", listOf(256 to 256, 512 to 512, 1024 to 1024), 512, 512, false)
            region = Region.ISLAND; regionInfo = "2 pulau UV dipilih."; recolour = Recolour(40, 120, 90); resSel = 512 to 512
            resInfo = "171 KB dengan mip (sekarang 171 KB); semua tekstur model ini ±1.23 MB."
        }
        wepSlots = (0..6).map { "${dir}_wep0$it.arc" to "Set $it (pl000_wep0$it.arc)" }; wepSrc = wepSlots[0].first; wepDst = wepSlots[1].first
        wepReport = listOf(ReportLine("wp000_00_BM → wp000_01_BM"), ReportLine("wp000_00 → wp000_01"), ReportLine("pl000_wep00.arc punya motion sendiri yang tidak ikut.", 'w'))
    }

    // ---------------------------------------------------------------------------------------------- screens
    @Test fun start() = shot("start", { UiState().apply { reopenName = "Sengoku Basara 3 - Utage (Japan).rvz" } })
    @Test fun startMessages() = shot("start-messages", { UiState().apply {
        reopenName = "Utage.iso"; startMsg = "Ini game RSBE01, bukan Sengoku BASARA 3 Utage (S3HJ08)."; startErr = true } })
    @Test fun startReading() = shot("start-reading", { UiState().apply { startProgress = "Membaca Sengoku Basara 3 - Utage (Japan).rvz…"; busy = startProgress } })
    @Test fun charsList() = shot("chars-list", { chars("chars") })
    @Test fun charsTextures() = shot("chars-textures", { chars("tex") })
    @Test fun charsWeapons() = shot("chars-weapons", { chars("wep") })
    @Test fun charsEmpty() = shot("chars-empty", { withGame(Section.CHARS).apply { changes = emptyList(); editFiles = 0; changeCount = 0; canUndo = false } })
    @Test fun allTex() = shot("alltex", { withGame(Section.ALLTEX).apply {
        atCount = "18.432 tekstur di 2.911 ARC (indeks tersimpan)"; atTotal = 18432
        atCats = listOf(0 to "Karakter & senjata (2.134)", 9 to "Menu & antarmuka (4.120)"); atFolders = listOf("rom/stage" to 6012, "rom/jpn" to 4120)
        atRows = IntArray(300) { it }; atShown = 120
        for (i in 0 until 24) { atThumbs[i] = picture(48, 48, i); atNames[i] = "tex_${i.toString().padStart(3, '0')}_BM" to "rom/stage/st00${i % 9}/st00${i % 9}.arc" }
        atEdited = setOf(2, 7)
    } })
    @Test fun allTexDetail() = shot("alltex-detail", { withGame(Section.ALLTEX) }) { ui ->
        ui.atPickInfo = "Warna mirip rgb(180, 32, 40) saja."; ui.atRecolour = Recolour(-30, 110, 100)
        DetailContent(ui, none, AllTexDetailUi(3, "st001_ground_BM", "256×256 · CMPR · 9 mip", "nativeWii/rom/stage/st001/st001.arc", "tex1_256x256_6f1c0d5a2e3b4c71_14",
            "Diubah: 512×512 (HD: hanya paket tekstur HD)", "Nama yang sama di 2 ARC lain: nativeWii/rom/stage/st001/m001.arc, nativeWii/rom/stage/st001/m002.arc", true,
            picture(128, 128, 5), 128, 128))
    }
    @Test fun modInfo() = shot("mod-info", { withGame(Section.MOD).apply {
        step = 0; form = ModForm("masamune-merah", "Masamune Jaket Merah", "1.0", "DeZer04", "Jaket Masamune jadi merah.", "CC BY 4.0")
        baseTags = listOf("jp" to "JP asli", "id@1.4.1" to "Full Patch Indo 1.4.1"); tested = listOf("jp"); preview = picture(160, 90, 4)
        previewInfo = "640×360 JPG, 38 KB, dari Karakter. Ikut sebagai preview.jpg."
    } })
    @Test fun modChanges() = shot("mod-changes", { withGame(Section.MOD).apply {
        step = 1; texMode = "b"; hdWarn = listOf(ReportLine("Nama tekstur HD cocok dengan base yang dipilih.", 'k')) } })
    @Test fun modCheck() = shot("mod-check", { withGame(Section.MOD).apply {
        step = 2; checked = true; form = ModForm("masamune-merah", "Masamune Jaket Merah", "1.0", "DeZer04")
        checkReport = listOf(ReportLine("Lolos: paket diterapkan ulang ke game-mu tanpa masalah.", 'k'),
            ReportLine("Masamune Jaket Merah 1.0 · masamune-merah · 3 file · 320 KB · preview.jpg"), ReportLine("Base: semua · diuji: jp"),
            ReportLine("player/pl000/pl000_model.arc · 1 member"), ReportLine("enemy/m001.arc · 1 member"), ReportLine("+ salinan: nativeWii/rom/enemy/m001.arc model\\game\\pl000\\pl000_body_BM", 'm'))
    } })
    @Test fun modExport() = shot("mod-export", { withGame(Section.MOD).apply {
        step = 3; modLog = "Paket: 3 file, 320 KB.\n  + salinan: nativeWii/rom/enemy/m001.arc model\\game\\pl000\\pl000_body_BM\nDiperiksa: paket diterapkan ulang ke game-mu tanpa masalah.\n"
    } })
    @Test fun drawer() = shot("drawer", { withGame(Section.CHARS) }) { DrawerContent(it, none) }
    @Test fun help() = shot("help", { UiState() }, panel { HelpContent(none) })
    @Test fun base() = shot("base", { UiState().apply { baseUsePatch = true; basePatchLabel = "SB3U-INDO-Full-v1.4.1.patch (Full Patch Indo 1.4.1)" } }) { ui ->
        Box(Modifier.fillMaxSize().background(LocalStudio.current.bg).padding(16.dp)) { BaseContent(ui, none) }
    }
}

/** the narrowest phones (360 dp, Nexus 5): the screens with the most side by side, same state as above */
class NarrowScreensTest : ScreensTest() {
    override val device: DeviceConfig get() = DeviceConfig.NEXUS_5
}
