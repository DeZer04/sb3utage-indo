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
import io.github.dezer04.sb3umodstudio.core.Dspw
import io.github.dezer04.sb3umodstudio.core.FxPiece
import io.github.dezer04.sb3umodstudio.core.Pcm
import io.github.dezer04.sb3umodstudio.core.SoundList
import io.github.dezer04.sb3umodstudio.core.studio.ChangeFile
import io.github.dezer04.sb3umodstudio.core.studio.ChangeRow
import io.github.dezer04.sb3umodstudio.core.studio.CharEntry
import io.github.dezer04.sb3umodstudio.core.studio.Chars
import io.github.dezer04.sb3umodstudio.core.studio.History
import io.github.dezer04.sb3umodstudio.core.studio.FxForm
import io.github.dezer04.sb3umodstudio.core.studio.ImportForm
import io.github.dezer04.sb3umodstudio.core.studio.ImportWarning
import io.github.dezer04.sb3umodstudio.core.studio.LightPart
import io.github.dezer04.sb3umodstudio.core.studio.LightView
import io.github.dezer04.sb3umodstudio.core.studio.Meter
import io.github.dezer04.sb3umodstudio.core.studio.ModForm
import io.github.dezer04.sb3umodstudio.core.studio.ModelPart
import io.github.dezer04.sb3umodstudio.core.studio.ModelEntry
import io.github.dezer04.sb3umodstudio.core.studio.ModelGroup
import io.github.dezer04.sb3umodstudio.core.studio.SkillModels
import io.github.dezer04.sb3umodstudio.core.studio.Recolour
import io.github.dezer04.sb3umodstudio.core.studio.Region
import io.github.dezer04.sb3umodstudio.core.studio.SoundPanel
import io.github.dezer04.sb3umodstudio.core.studio.SoundRow
import io.github.dezer04.sb3umodstudio.core.studio.SoundWork
import io.github.dezer04.sb3umodstudio.fx.FxCanvas
import io.github.dezer04.sb3umodstudio.ui.AllTexDetailUi
import io.github.dezer04.sb3umodstudio.ui.BaseContent
import io.github.dezer04.sb3umodstudio.ui.CheckUi
import io.github.dezer04.sb3umodstudio.ui.DetailContent
import io.github.dezer04.sb3umodstudio.ui.DrawerContent
import io.github.dezer04.sb3umodstudio.ui.HeavyUi
import io.github.dezer04.sb3umodstudio.ui.HelpContent
import io.github.dezer04.sb3umodstudio.ui.ImportUi
import io.github.dezer04.sb3umodstudio.ui.ColourPicker
import io.github.dezer04.sb3umodstudio.ui.FxCardUi
import io.github.dezer04.sb3umodstudio.ui.FxLayerUi
import io.github.dezer04.sb3umodstudio.ui.FxOpenUi
import io.github.dezer04.sb3umodstudio.ui.FxPic
import io.github.dezer04.sb3umodstudio.ui.FxSwapUi
import io.github.dezer04.sb3umodstudio.ui.LightUi
import io.github.dezer04.sb3umodstudio.ui.LocalStudio
import io.github.dezer04.sb3umodstudio.ui.MotionGroupUi
import io.github.dezer04.sb3umodstudio.ui.ReportLine
import io.github.dezer04.sb3umodstudio.ui.Section
import io.github.dezer04.sb3umodstudio.ui.SoundMod
import io.github.dezer04.sb3umodstudio.ui.SoundOpenUi
import io.github.dezer04.sb3umodstudio.ui.SoundSrcUi
import io.github.dezer04.sb3umodstudio.ui.StudioActions
import io.github.dezer04.sb3umodstudio.ui.StudioApp
import io.github.dezer04.sb3umodstudio.ui.StudioTheme
import io.github.dezer04.sb3umodstudio.ui.TexRefUi
import io.github.dezer04.sb3umodstudio.ui.TexSelUi
import io.github.dezer04.sb3umodstudio.ui.UiState
import org.junit.Rule
import org.junit.Test

/**
 * Screenshots of every screen of the app on the JVM (Paparazzi / layoutlib), light and dark, phone width
 * (Pixel 5: 393 dp). The state is filled by hand (no game files, no GL: the 3D view is the stage backdrop).
 * Record: gradle :app:recordPaparazziDebug (PNGs in app/src/test/snapshots/images); verify: :app:verifyPaparazziDebug.
 */
abstract class Screens(sharp: Boolean = false) {
    protected open val device: DeviceConfig get() = DeviceConfig.PIXEL_5
    @get:Rule val paparazzi by lazy { Paparazzi(deviceConfig = device, maxPercentDifference = 0.5, useDeviceResolution = sharp) }
    protected val none = object : StudioActions {}

    protected fun shot(name: String, ui: () -> UiState, content: @Composable (UiState) -> Unit = { StudioApp(it, none) }) {
        for (theme in listOf("light", "dark")) {
            val state = ui()
            paparazzi.snapshot("$name-$theme") { StudioTheme(theme) { content(state) } }
        }
    }
    protected fun panel(content: @Composable () -> Unit): @Composable (UiState) -> Unit = {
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
            ChangeFile("nativeWii/sound/stream/bgm/data/bgm_bs000_date.dspw", "Musik: Date Masamune", emptyList(), sound = "lagu-baru.mp3 · 2:31, berulang dari 12,4 dtk"),
        )
        editFiles = 3; changeCount = 4; canUndo = true; undoLabel = "Tukar senjata: pl008_wep00.arc → pl008_wep01.arc"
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
        motionGroups = listOf(MotionGroupUi("Gerak dasar", listOf("0:0" to "Siaga (#0) · 80 f · berulang", "0:1" to "Gerak #1 · 31 f")))
        motionKey = "0:0"; motionLabel = "Siaga (#0) · 80 f · berulang"; playing = true; frame = 20f; frames = 79f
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

    /** a picture like FxCanvas makes them: glows and streaks of light on the night */
    protected fun fxPicture(w: Int, h: Int, seed: Int): ImageBitmap = FxCanvas.paint(List(9) { i ->
        val a = (seed * 53 + i * 41) % 100 / 100.0; val b = (seed * 31 + i * 67) % 100 / 100.0; val big = h * (0.25 + 0.5 * b)
        val rgb = listOf(doubleArrayOf(60.0, 110.0, 255.0), doubleArrayOf(255.0, 120.0, 40.0), doubleArrayOf(90.0, 230.0, 140.0))[(seed + i / 4) % 3]
        FxPiece(null, rgb + doubleArrayOf(230.0), w * (0.2 + 0.6 * a), h * (0.25 + 0.5 * b), if (i % 3 == 0) big / 4 else big, big, a * 3, 0.7, false)
    }, w, h).asImageBitmap()
    protected fun efek() = chars("efek").apply {
        sheet = "full"; fx.pl = "pl000"; fx.chars = Chars.NAMES.mapIndexed { i, n -> "pl" + i.toString().padStart(3, '0') to i.toString().padStart(3, '0') + " · " + n }
        fx.count = "26 efek · 2 diubah"
        fx.cards = listOf(FxCardUi(0, "Efek 000", "Kombo 1, Kombo 2, Kombo 3 +4 gerak", true, false), FxCardUi(1, "Efek 006", "Serangan #110", false, false), FxCardUi(2, "Efek 014 dari Fuma Kotaro", "Serangan udara 1, Serangan turun: mendarat", true, false),
            FxCardUi(3, "Efek 021", "dijalankan kode game (jurus, Basara, dll.)", false, true), FxCardUi(4, "Efek 022", "dipanggil efek lain atau kode game", false, false), FxCardUi(5, "Efek 023", "Tangkis", false, false))
        for (i in 0..4) fx.pics[i] = FxPic(fxPicture(224, 168, i), listOf(0x3c6eff, 0xff7828, 0xa0c0ff))
    }
    protected fun oneEffect() = efek().apply {
        fx.open = FxOpenUi(0, "Efek 000", "Kombo 1, Kombo 2, Kombo 3, Kombo 4, Serangan #110 +2 gerak", true, false, listOf(1L to "Kelompok 1", 2L to "Kelompok 2"), 100, false, "some",
            listOf(FxLayerUi(0, "Kepingan", "smk00 ×6", 0x7c7c7c, true), FxLayerUi(1, "Jejak senjata", "com01 ×1", 0x192ffe, true), FxLayerUi(2, "Lingkaran di tanah", "com00_ring_long_name ×2 · menggelapkan", 0x50a0ff, false)), listOf("pl000_e00_BM", "pl000_e01_BM"))
        fx.big = fxPicture(624, 360, 7)
    }

    protected fun model3d() = chars("m3d").apply {
        sheet = "half"
        m3dBudget = listOf(Meter("Segitiga", "8.214", 0.41f), Meter("Titik (unik)", "23.480", 0.78f, true), Meter("Matriks per batch", "≤ 10", 1f), Meter("Ukuran model", "512 KB", 0.5f))
        m3dParts = listOf(ModelPart("pl000_body", 3120, listOf("body_mt"), false), ModelPart("pl000_jinbaori_long_name_part", 1804, listOf("cloth_mt", "cloth_edge_mt"), false),
            ModelPart("pl000_helmet", 960, emptyList(), true))
        m3dPicked = "pl000_body"
    }
    protected fun importing() = model3d().apply {
        imp = ImportUi("kasa_hat.glb · 1 mesh · 1.204 titik · 1.920 segitiga · ±62 cm · anak dari body_j004",
            listOf(ImportWarning("1 mesh tanpa UV: teksturnya akan tampil satu warna. Buat UV di Blender (U › Smart UV Project).", 'w'), ImportWarning("Normal tidak ada: dihitung otomatis.", 'i')),
            true, true, listOf(0 to "root", 1 to "body_j004"), listOf("body_mt", "cloth_mt"), listOf("pl000_body" to "pl000_body (3.120 segitiga)", "*" to "Semua bagian"))
        impForm = ImportForm(joint = 1, px = 3.0, py = -2.5, material = "body_mt", target = "pl000_body")
    }
    protected fun light(state: LightView) = model3d().apply {
        light = LightUi(listOf(LightPart("*", "Semua bagian"), LightPart("pl000_body", "pl000_body (3.120 segitiga)")), 960, true, true); lightKeep = 62; lightView = state
    }
    // Suara: names and texts by the core, as the app shows them
    private fun rows(kind: String) = when (kind) {
        "music" -> listOf("bgm_bs000_date", "bgm_bs001_sanada", "bgm_bs002_ishida", "bgm_etc005_over", "bgm_sys001_title").map { "${SoundList.MUSIC_DIR}/$it.dspw" }
        else -> listOf("001", "002", "003", "010", "020", "500", "501", "600").map { "${SoundList.SOUND}voice/3h000/data/3h000_$it.dspw" }
    }.map { SoundRow(it, SoundList.name(it, Chars::name)) }
    protected fun suara(kind: String) = chars("suara").apply {
        sheet = "full"                                   // as the app does when the tab opens
        snd.kind = kind; snd.char = "pl000"; snd.rows = rows(kind); snd.groups = SoundPanel.groups(snd.rows!!, kind, "pl000")
        snd.rows!!.forEachIndexed { i, r -> snd.lengths[r.path] = if (kind == "music") 151.0 + i * 31 else 1.2 + i * 0.7 }
        snd.mods = snd.rows!!.drop(1).take(1).associate { it.path to SoundMod("rekaman mikrofon · 1,9 dtk", 34000, 1.9) }; snd.playing = "row:" + snd.rows!![2].path
    }
    protected fun soundInfo(kind: String) = if (kind == "music") Dspw.Info(9_000_000, 151L * 32000, 32000, 2, Dspw.Loop(12L * 32000, 150L * 32000)) else Dspw.Info(60_000, 3L * 28000 + 20000, 28000, 1, null)
    /** a sound that is open, with one of the mod in its place */
    protected fun oneSound(kind: String) = suara(kind).apply {
        val r = snd.rows!![1]; val i = soundInfo(kind); snd.playing = null
        snd.open = SoundOpenUi(r.path, r.title, SoundPanel.about(r.name, i), kind == "music", false, SoundPanel.lengthRule(kind, i), true)
        snd.orig = peaks(5, 0.55f)
    }
    private fun peaks(seed: Int, top: Float) = FloatArray(1200) { k -> val i = k / 2; val e = top * Math.abs(Math.sin(i / (30.0 + seed)) * Math.sin(i / 7.0 + seed)).toFloat() + 0.02f; if (k % 2 == 0) -e else e }
    protected fun editSound(ui: UiState) = ui.apply {
        val music = snd.kind == "music"; val i = soundInfo(snd.kind); val rate = i.rate.toInt(); val n = if (music) 171 * rate else 5 * rate
        val w = SoundWork(snd.kind, i, if (music) "lagu-baru-dari-studio-kecil.mp3" else "rekaman mikrofon", n, Pcm.Range(rate / 2, n - rate / 4), !music)
        val p = w.first.copy(gain = -3.5).let { if (music) w.from(it, 20 * rate) else it }
        snd.src = SoundSrcUi(w, peaks(2, 0.8f)); snd.p = p
        val used = if (music) p.end - p.start else i.samples.toInt()
        snd.hints = w.hints(p, Pcm.Level(-2.0, -18.0), Pcm.Result(emptyList(), if (music) Dspw.Loop(20L * rate, n - 1L) else null, Pcm.Info(if (music) 0 else rate / 2, 0, if (music) 7.0 else 0.0, 0, used, used.toDouble() / rate, -1.0, -20.0)))
    }
    protected fun heavyCheck(kind: Char, title: String, text: String, advice: List<Pair<String, String>> = emptyList()) = CheckUi(kind, title, text, listOf(HeavyUi("pl000", "3,4", "0,55", "nativeWii/rom/player/pl000/pl000_model.arc", "model\\game\\pl000\\pl000")),
        listOf("Masamune Jaket Merah 1.0 · masamune-merah · 3 file · 320 KB · preview.jpg", "Base: semua · diuji: jp", "player/pl000/pl000_model.arc · 1 member", "+ salinan: nativeWii/rom/enemy/m001.arc model\\game\\pl000\\pl000_body_BM"), advice)

}

open class ScreensTest : Screens() {
    @Test fun efekList() = shot("efek-list", { efek() })
    @Test fun efekTint() = shot("efek-tint", { efek().apply { fx.form = FxForm("tint", tint = 0x8a3bff, white = true, alpha = 80) } })
    @Test fun efekNoChar() = shot("efek-empty", { efek().apply { fx.pl = null; fx.cards = emptyList(); fx.empty = "Pilih karakter dulu, nanti semua efeknya tampil di sini." } })
    @Test fun efekOne() = shot("efek-one", { oneEffect().apply { fx.form = FxForm(hue = 40) } })
    @Test fun efekSwap() = shot("efek-swap", { oneEffect().apply { fx.swap = FxSwapUi("pl008", listOf(4 to "Efek 014 · Serangan #112"), 4, listOf(1L to "Hanya kelompok 1"), 0, "Efek 014 dari Fuma Kotaro") } })
    @Test fun efekColour() = shot("efek-colour", { UiState() }, panel { ColourPicker(0x8a3bff, {}, {}) })
    @Test fun suaraVoices() = shot("suara-voices", { suara("voice") })
    @Test fun suaraMusic() = shot("suara-music", { suara("music").apply { snd.waiting = snd.playing; snd.playing = null; snd.mods = snd.rows!!.take(3).associate { it.path to SoundMod("lagu.mp3 · 4:57", 19L shl 20, 297.0) } } })
    @Test fun suaraNoChar() = shot("suara-empty", { chars("suara").apply { sheet = "full"; snd.rows = emptyList(); snd.empty = "Pilih karakter dulu, nanti suaranya tampil di sini. Musik dan cutscene bisa langsung dibuka." } })
    @Test fun suaraPick() = shot("suara-pick", { oneSound("voice").apply { snd.pick = "Mikrofon tidak diizinkan. Kalau mau merekam, izinkan mikrofon untuk aplikasi ini di setelan HP, lalu tekan Rekam lagi. Atau pilih file suara."; snd.pickErr = true; snd.micSettings = true } })
    @Test fun suaraRecording() = shot("suara-recording", { oneSound("voice").apply { snd.recording = true; snd.pick = "Merekam… 2,4 dtk (aslinya 3,7 dtk)"; snd.mods = emptyMap() } })
    @Test fun suaraVoiceEdit() = shot("suara-voice-edit", { editSound(oneSound("voice")).apply { snd.waiting = "result" } })
    @Test fun suaraMusicEdit() = shot("suara-music-edit", { editSound(oneSound("music")) })
    @Test fun start() = shot("start", { UiState().apply { reopenName = "Sengoku Basara 3 - Utage (Japan).rvz" } })
    @Test fun startMessages() = shot("start-messages", { UiState().apply {
        reopenName = "Utage.iso"; startMsg = "Ini game RSBE01, bukan Sengoku BASARA 3 Utage (S3HJ08)."; startErr = true } })
    @Test fun startReading() = shot("start-reading", { UiState().apply { startProgress = "Membaca Sengoku Basara 3 - Utage (Japan).rvz…"; busy = startProgress } })
    @Test fun charsList() = shot("chars-list", { chars("chars") })
    @Test fun charsSkill() = shot("chars-skill", { chars("chars").apply {
        val dir = "nativeWii/rom/player/pl024/pl024"; chars = chars.filter { it.pl == "pl024" }; openChars.clear(); openChars.add("pl024")
        groups["pl024"] = listOf(ModelGroup("Senjata bawaan", listOf(ModelEntry("${dir}_def.arc", "model\\game\\pl024\\wp024_08"))),
            ModelGroup(SkillModels.TITLE, listOf("_zab0" to "07", "_ab" to "09", "_b" to "10", "_b" to "11", "_bb" to "12", "_bb" to "13", "_bb" to "14").map { (f, k) -> ModelEntry("$dir$f.arc", "model\\game\\pl024\\wp024_$k") }))
        editedPaths = setOf("${dir}_ab.arc"); model = groups["pl024"]!![1].models[1]; modelLabel = "wp024_09"
    } })
    @Test fun charsTextures() = shot("chars-textures", { chars("tex") })
    @Test fun charsWeapons() = shot("chars-weapons", { chars("wep") })
    @Test fun model3dPanel() = shot("m3d", { model3d().apply { m3dHeavy = "3,4" } })
    @Test fun model3dFull() = shot("m3d-full", { model3d().apply { sheet = "full"; m3dResult = "m3d_kasa_hat: 1920 segitiga, 14 batch (maks 3 matriks), 0 envelope baru" } })
    @Test fun model3dImport() = shot("m3d-import", { importing() })
    @Test fun model3dImportTurn() = shot("m3d-import-view", { importing().apply { impMode = "turn"; impDrag = true } })
    @Test fun model3dLight() = shot("m3d-light", { light(LightView(8214, 5093, "1.612", "988", 0.61f, "Tanda \"Model berat\" hilang.", "Titiknya masih lebih dari 2 kali aslinya. Makin sedikit, makin ringan di HP.", 'k', true)).apply { sheet = "full" } })
    @Test fun model3dLightHeavy() = shot("m3d-light-heavy", { light(LightView(8214, 7800, "1.612", "1.540", 0.95f, "Masih berat.", "Kurangi 212 KB lagi supaya tanda \"Model berat\" hilang.", 'w', true)) })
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
        step = 2; checked = true; checkedSum = "aman"; form = ModForm("masamune-merah", "Masamune Jaket Merah", "1.0", "DeZer04")
        check = heavyCheck('k', "Aman.", "Tidak ditemukan penyebab crash yang dikenal.")
    } })
    @Test fun modCheckFailed() = shot("mod-check-failed", { withGame(Section.MOD).apply { step = 2; checkError = "Belum ada perubahan untuk diekspor." } })
    @Test fun modExport() = shot("mod-export", { withGame(Section.MOD).apply {
        step = 3; modLog = "Paket: 3 file, 320 KB.\n  + salinan: nativeWii/rom/enemy/m001.arc model\\game\\pl000\\pl000_body_BM\nDiperiksa: paket diterapkan ulang ke game-mu tanpa masalah.\n"
    } })
    @Test fun modSend() = shot("mod-send", { withGame(Section.MOD).apply {
        step = 3; exportNote = CheckUi('k', "Mod siap dikirim.", "", emptyList(), emptyList()); sent = "Download/SB3Utage Mod Studio/masamune-merah-1.0.sb3umod"
    } })
    @Test fun drawer() = shot("drawer", { withGame(Section.CHARS) }) { DrawerContent(it, none) }
    @Test fun help() = shot("help", { UiState() }, panel { HelpContent(none) })
    @Test fun base() = shot("base", { UiState().apply { baseUsePatch = true; basePatchLabel = "SB3U-INDO-Full-v1.4.1.patch (Full Patch Indo 1.4.1)" } }) { ui ->
        Box(Modifier.fillMaxSize().background(LocalStudio.current.bg).padding(16.dp)) { BaseContent(ui, none) }
    }
}

/** panels longer than a phone in one picture (393 dp wide): every control, the folded parts open */
class LongScreensTest : Screens(sharp = true) {
    override val device: DeviceConfig get() = DeviceConfig.PIXEL_5.copy(screenWidth = 786, screenHeight = 3700, density = com.android.resources.Density.XHIGH, xdpi = 320, ydpi = 320)
    @org.junit.Before fun open() { io.github.dezer04.sb3umodstudio.ui.foldsOpen = true }
    @org.junit.After fun close() { io.github.dezer04.sb3umodstudio.ui.foldsOpen = false }

    @Test fun startPage() = shot("long-start", { UiState().apply { reopenName = "Sengoku Basara 3 - Utage (Japan).rvz" } })
    @Test fun model3dPage() = shot("long-m3d", { model3d().apply { sheet = "full"; m3dHeavy = "3,4"; m3dResult = "m3d_kasa_hat: 1920 segitiga, 14 batch (maks 3 matriks), 0 envelope baru" } })
    @Test fun importPage() = shot("long-import", { importing().apply { sheet = "full"; impForm = impForm.copy(replace = true, skin = true, tex = "png"); impPng = "kain_merah.png (512×512)" } })
    @Test fun lightPage() = shot("long-light", { light(LightView(8214, 7800, "1.612", "1.540", 0.95f, "Masih berat.", "Kurangi 212 KB lagi supaya tanda \"Model berat\" hilang.", 'w', true)).apply { sheet = "full"; lightDrop = true } })
    @Test fun efekPage() = shot("long-efek", { oneEffect().apply { fx.form = FxForm("tint", tint = 0xff8a1f); fx.swap = FxSwapUi("pl008", listOf(4 to "Efek 014 · Serangan #112"), 4, listOf(1L to "Hanya kelompok 1"), 0, "Efek 014 dari Fuma Kotaro") } })
    @Test fun suaraVoicePage() = shot("long-suara-voice", { editSound(oneSound("voice")).apply { snd.progress = 0.42f } })
    @Test fun suaraMusicPage() = shot("long-suara-music", { editSound(oneSound("music")).apply { snd.playing = "result" } })
    @Test fun checkPage() = shot("long-check", { withGame(Section.MOD).apply { step = 2; checked = true; checkedSum = "akan crash"
        check = heavyCheck('e', "Akan crash.", "Ada data rusak yang bisa menghentikan game.",
            listOf("Model punya bagian tambahan yang tidak muat di memori game." to "Mod ini dibuat dengan Mod Studio lama. Buat ulang aksesorinya di Mod Studio terbaru, lalu ekspor lagi.",
                "Ada tekstur yang rusak atau salah ukuran." to "Impor ulang gambarnya, paling besar 1024x1024.")) } })
    @Test fun sendPage() = shot("long-send", { withGame(Section.MOD).apply { step = 3; checked = true; checkedSum = "aman"
        exportNote = CheckUi('k', "Mod siap dikirim.", "", emptyList(), emptyList()); sent = "Download/SB3Utage Mod Studio/masamune-merah-1.0.sb3umod"
        modLog = "Paket: 3 file, 320 KB.\nDiperiksa: paket diterapkan ulang ke game-mu tanpa masalah.\nAman: Tidak ditemukan penyebab crash yang dikenal.\nDisimpan: Download/SB3Utage Mod Studio/masamune-merah-1.0.sb3umod\n" } })
}

/** the narrowest phones (360 dp, Nexus 5): the screens with the most side by side, same state as above */
class NarrowScreensTest : ScreensTest() {
    override val device: DeviceConfig get() = DeviceConfig.NEXUS_5
}
