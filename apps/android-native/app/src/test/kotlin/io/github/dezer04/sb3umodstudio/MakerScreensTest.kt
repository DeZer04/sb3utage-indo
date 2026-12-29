package io.github.dezer04.sb3umodstudio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import io.github.dezer04.sb3umodstudio.core.BaseInfo
import io.github.dezer04.sb3umodstudio.core.CharCore
import io.github.dezer04.sb3umodstudio.core.CharFx
import io.github.dezer04.sb3umodstudio.core.CharNote
import io.github.dezer04.sb3umodstudio.core.Draft
import io.github.dezer04.sb3umodstudio.core.DraftStore
import io.github.dezer04.sb3umodstudio.core.Expert
import io.github.dezer04.sb3umodstudio.core.FxChoice
import io.github.dezer04.sb3umodstudio.core.FxTone
import io.github.dezer04.sb3umodstudio.core.OwnFile
import io.github.dezer04.sb3umodstudio.core.PartColour
import io.github.dezer04.sb3umodstudio.core.Rgba
import io.github.dezer04.sb3umodstudio.core.Roster
import io.github.dezer04.sb3umodstudio.core.WeaponChoice
import io.github.dezer04.sb3umodstudio.ui.MakerActions
import io.github.dezer04.sb3umodstudio.ui.Section
import io.github.dezer04.sb3umodstudio.ui.StepForm
import io.github.dezer04.sb3umodstudio.ui.UiState
import io.github.dezer04.sb3umodstudio.ui.foldsOpen
import org.junit.After
import org.junit.Test

/** Screenshots of Buat Karakter: whole screens on a phone and a narrow one; each step's form at full length */
abstract class MakerScreens(sharp: Boolean = false) : Screens(sharp) {
    private val quiet = object : MakerActions {}
    protected fun maker(step: String?, change: (Draft) -> Draft = { it }) = withGame(Section.MAKER).apply {
        changes = emptyList(); editFiles = 0; changeCount = 0; canUndo = false
        val m = maker
        m.list = listOf(DraftStore.Entry("a", "Kaze Rin", 2, 1798520000000, false), DraftStore.Entry("b", "", 23, 1798430000000, false))
        m.faces = CharCore.FIRST_BASES.associateWith { picture(72, 72, it) }
        m.info = BaseInfo(2, 24000.0, 260.0, 140.0, List(7) { it * 10 })
        m.sums = mapOf("base" to "Ishida Mitsunari", "name" to "Kaze Rin", "colour" to "2 bagian", "weapon" to "asli", "picture" to "sudah ada", "strength" to "sama", "moves" to "jurus dan efek diubah", "check" to "siap")
        m.parts = listOf("body" to "Baju", "coat" to "Jubah", "hair" to "Rambut")
        m.now = mapOf("health" to 24000, "defense" to 140)
        m.grid = picture(192, 400, 1); m.big = picture(408, 350, 2); m.bust = picture(128, 128, 3)
        m.fxPics = CharFx.GROUPS.withIndex().associate { (i, g) -> g to picture(200, 150, i) }
        m.fxOthers = Roster.BASES.filter { it.id != 2 }.map { it.id to it.name }
        if (step != null) m.d = change(Draft("a", base = 2, name = "Kaze Rin", army = "Angin", author = "DeZer04", step = step, cg = Rgba(ByteArray(512 * 512 * 4), 512, 512), photo = true,
            colours = mapOf("body" to PartColour(true, 340.0, 1.4, 1.2), "hair" to PartColour(true, 45.0, 1.0, 2.0))))
    }
    /** one form, however long it is */
    protected fun form(name: String, state: () -> UiState) = shot(name, state) { ui -> panel { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { StepForm(ui.maker, quiet, ui.maker.d!!) } }(ui) }
    protected val own = OwnFile("naga-merah.glb", ByteArray(4))
    protected val notes = listOf(CharNote("warn", "MANY", "Modelmu 18.400 segitiga; di game jadi 9.400.", "model"), CharNote("info", "X", "Gambar yang lebih besar dari 1024 dikecilkan.", "model"))
    @After fun folds() { foldsOpen = false }
}
open class MakerScreensTest : MakerScreens() {
    @Test fun home() = shot("maker-home", { maker(null) })
    @Test fun empty() = shot("maker-empty", { maker(null).apply { maker.list = emptyList() } })
    @Test fun base() = shot("maker-base", { maker("base") })
    @Test fun name() = shot("maker-name", { maker("name") })
    @Test fun look() = shot("maker-look", { maker("colour") })
    @Test fun moves() = shot("maker-moves", { maker("moves") })
    @Test fun saved() = shot("maker-saved", { maker("check").apply { maker.saved = "kaze-rin-1pyb-1.0.sb3umod" to 1167; maker.check = listOf(CharNote("info", "KAMON", "Lambang kosong. Game menampilkan lambang karakter asalnya.")) } })
}
class NarrowMakerScreensTest : MakerScreensTest() { override val device: DeviceConfig get() = DeviceConfig.NEXUS_5 }
class LongMakerScreensTest : MakerScreens(sharp = true) {
    override val device: DeviceConfig get() = DeviceConfig.PIXEL_5.copy(screenWidth = 786, screenHeight = 2900, density = com.android.resources.Density.XHIGH, xdpi = 320, ydpi = 320)
    @Test fun lookOwn() = form("long-maker-look") { maker("colour") { it.copy(model = own.with(add = true)) }.apply { maker.notes = notes; maker.modelInfo = "9.400 segitiga di game" } }
    @Test fun weaponOwn() = form("long-maker-weapon") { maker("weapon") { it.copy(weapon = WeaponChoice(PartColour(true, 0.0, 1.2, 1.4), own, true)) }.apply { maker.weaponInfo = "2.100 segitiga di game" } }
    @Test fun pictures() = form("long-maker-picture") { maker("picture") { it.copy(photo = false, kamon = Rgba(ByteArray(256 * 256 * 4), 256, 256), source = "Gambar sendiri", mine = true) } }
    @Test fun strength() = form("long-maker-strength") { foldsOpen = true; maker("strength") { it.copy(ally = 14, expert = Expert(hp = 30000.0)) } }
    @Test fun notReady() = form("long-maker-check") { maker("check").apply { maker.check = listOf(CharNote("stop", "NAME", "Nama karakter belum diisi."), CharNote("stop", "ID_LONG", "Kode karakter ini terlalu panjang untuk game."), CharNote("warn", "SAME", "Warna belum diubah."), CharNote("info", "K", "Lambang kosong.")) } }
}
class LongestMakerScreensTest : MakerScreens(sharp = true) {
    override val device: DeviceConfig get() = DeviceConfig.PIXEL_5.copy(screenWidth = 786, screenHeight = 5400, density = com.android.resources.Density.XHIGH, xdpi = 320, ydpi = 320)
    @Test fun moves() = form("long-maker-moves") { foldsOpen = true
        maker("moves") { it.copy(fx = FxChoice(FxTone(true, 120.0, 1.4, 1.0), mapOf("ougi" to FxTone(true, 210.0, 1.4, 1.0)), mapOf("square" to 8))) } }
}
