// What the screens show (Compose state) and what they can ask for (StudioActions). The view model fills the state from
// the studio's worker thread; the screenshot tests fill it by hand and pass no-op actions.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import io.github.dezer04.sb3umodstudio.core.studio.History
import io.github.dezer04.sb3umodstudio.core.studio.ChangeFile
import io.github.dezer04.sb3umodstudio.core.studio.ChangeRow
import io.github.dezer04.sb3umodstudio.core.studio.CharEntry
import io.github.dezer04.sb3umodstudio.core.studio.ModForm
import io.github.dezer04.sb3umodstudio.core.studio.ModelEntry
import io.github.dezer04.sb3umodstudio.core.studio.ModelGroup
import io.github.dezer04.sb3umodstudio.core.studio.Recolour
import io.github.dezer04.sb3umodstudio.core.studio.Region
import io.github.dezer04.sb3umodstudio.core.studio.TexFilter

enum class Section(val label: String) { START("Mulai"), CHARS("Karakter"), ALLTEX("Tekstur"), MOD("Mod") }

class Toast(val id: Long, val text: String, val err: Boolean, val action: String? = null, val run: (() -> Unit)? = null)
class Confirm(val title: String, val text: String, val ok: String, val cancel: String, val onOk: () -> Unit, val onCancel: () -> Unit = {})

class TexRefUi(val name: String, val found: Boolean, val thumb: ImageBitmap?, val edited: Boolean)
class TexSelUi(val name: String, val header: String, val sizes: List<Pair<Int, Int>>, val w: Int, val h: Int, val palette: Boolean)
class MotionGroupUi(val label: String, val items: List<Pair<String, String>>)       // (key "k:index", label)
class ReportLine(val text: String, val kind: Char = ' ')                            // 'e' error, 'w' warning, 'k' ok, ' ' plain, 'm' muted

class AllTexDetailUi(val i: Int, val name: String, val info: String, val arc: String, val dolphin: String, val edited: String?, val copies: String,
                     val hasCopies: Boolean, val image: ImageBitmap?, val w: Int, val h: Int)

class UiState {
    // ---------------------------------------------------------------------------------------------- shell
    var section by mutableStateOf(Section.START)
    var hasGame by mutableStateOf(false)
    var gameName by mutableStateOf("Belum ada game")
    var gameDetail by mutableStateOf("")
    var baseLabel by mutableStateOf("JP asli")
    var theme by mutableStateOf("")
    var busy by mutableStateOf<String?>(null)
    var status by mutableStateOf("")
    var statusErr by mutableStateOf(false)
    val toasts = mutableStateListOf<Toast>()
    var canUndo by mutableStateOf(false)
    var canRedo by mutableStateOf(false)
    var undoLabel by mutableStateOf("")
    var redoLabel by mutableStateOf("")
    var editFiles by mutableStateOf(0)
    var changeCount by mutableStateOf(0)
    var changes by mutableStateOf<List<ChangeFile>>(emptyList())
    var history by mutableStateOf<List<History.Item>>(emptyList())
    var drawerOpen by mutableStateOf(false)
    var helpOpen by mutableStateOf(false)
    var baseOpen by mutableStateOf(false)
    var confirm by mutableStateOf<Confirm?>(null)
    var smallScreenRam by mutableStateOf(true)

    // ---------------------------------------------------------------------------------------------- base dialog
    var baseUsePatch by mutableStateOf(false)
    var basePatchLabel by mutableStateOf("Belum ada file .patch.")

    // ---------------------------------------------------------------------------------------------- start
    var startMsg by mutableStateOf("")
    var startErr by mutableStateOf(false)
    var reopenName by mutableStateOf<String?>(null)
    var startProgress by mutableStateOf<String?>(null)

    // ---------------------------------------------------------------------------------------------- Karakter
    var chars by mutableStateOf<List<CharEntry>>(emptyList())
    var charFilter by mutableStateOf("")
    val openChars = mutableStateListOf<String>()
    val groups = mutableStateMapOf<String, List<ModelGroup>?>()
    val groupErr = mutableStateMapOf<String, String>()
    var editedPaths by mutableStateOf<Set<String>>(emptySet())
    var model by mutableStateOf<ModelEntry?>(null)
    var modelLabel by mutableStateOf("")
    var viewMsg by mutableStateOf<String?>("Pilih karakter, lalu modelnya.")
    var texRefs by mutableStateOf<List<TexRefUi>>(emptyList())
    var tex by mutableStateOf<TexSelUi?>(null)
    var region by mutableStateOf(Region.ALL)
    var regionInfo by mutableStateOf("")
    var recolour by mutableStateOf(Recolour())
    var tol by mutableStateOf(18)
    var resSel by mutableStateOf<Pair<Int, Int>?>(null)
    var resInfo by mutableStateOf("")
    var splitSize by mutableStateOf(512)
    var splitFill by mutableStateOf(false)
    var splitInfo by mutableStateOf("")
    var motionGroups by mutableStateOf<List<MotionGroupUi>>(emptyList())
    var motionKey by mutableStateOf("")
    var motionLabel by mutableStateOf("Pose diam")
    var playing by mutableStateOf(false)
    var frame by mutableStateOf(0f)
    var frames by mutableStateOf(1f)
    var weaponChoices by mutableStateOf<List<Pair<String, String>>>(emptyList())     // (value, label)
    var weaponSel by mutableStateOf("")
    var wepInfo by mutableStateOf("")
    var debugMode by mutableStateOf(0)
    var bones by mutableStateOf(false)
    var panelTab by mutableStateOf("chars")
    var sheet by mutableStateOf("half")              // peek / half / full
    // Senjata tab
    var wepCostume by mutableStateOf(1)
    var wepSlots by mutableStateOf<List<Pair<String, String>>>(emptyList())         // (path, label)
    var wepSrc by mutableStateOf("")
    var wepDst by mutableStateOf("")
    var wepReport by mutableStateOf<List<ReportLine>>(emptyList())

    // ---------------------------------------------------------------------------------------------- Semua Tekstur
    var atCount by mutableStateOf("")
    var atFilter by mutableStateOf(TexFilter())
    var atCats by mutableStateOf<List<Pair<Int, String>>>(emptyList())
    var atGroups by mutableStateOf<List<Pair<String, Int>>>(emptyList())
    var atFolders by mutableStateOf<List<Pair<String, Int>>>(emptyList())
    var atTotal by mutableStateOf(0)
    var atRows by mutableStateOf(IntArray(0))
    var atShown by mutableStateOf(0)
    val atThumbs = mutableStateMapOf<Int, ImageBitmap>()
    val atNames = mutableStateMapOf<Int, Pair<String, String>>()                    // row -> (short name, arc)
    var atEdited by mutableStateOf<Set<Int>>(emptySet())
    var atDetail by mutableStateOf<AllTexDetailUi?>(null)
    var atZoom by mutableStateOf("fit")
    var atPickInfo by mutableStateOf("Seluruh tekstur (ketuk gambar untuk memilih warna yang mirip saja).")
    var atRecolour by mutableStateOf(Recolour())
    var atTol by mutableStateOf(18)
    var atBack by mutableStateOf(false)

    // ---------------------------------------------------------------------------------------------- Mod
    var step by mutableStateOf(0)
    var form by mutableStateOf(ModForm())
    var baseTags by mutableStateOf<List<Pair<String, String>>>(listOf("jp" to "JP asli"))
    var tested by mutableStateOf<List<String>>(listOf("jp"))
    var basesOnly by mutableStateOf(false)
    var preview by mutableStateOf<ImageBitmap?>(null)
    var previewInfo by mutableStateOf("Belum ada gambar.")
    var texMode by mutableStateOf("a")
    var hdBoth by mutableStateOf(false)
    var hdMips by mutableStateOf(true)
    var hdWarn by mutableStateOf<List<ReportLine>>(emptyList())
    var checkReport by mutableStateOf<List<ReportLine>>(emptyList())
    var checked by mutableStateOf(false)
    var modLog by mutableStateOf("")
}

/** what the screens ask for; every method has a no-op default (screenshot tests) */
interface StudioActions {
    // shell
    fun go(s: Section) {}
    fun cycleTheme() {}
    fun undo() {}
    fun redo() {}
    fun gotoHistory(n: Int) {}
    fun revert(path: String, row: ChangeRow?) {}
    fun dismissToast(t: Toast) {}
    fun openLink(url: String) {}
    // start + base
    fun pickDisc() {}
    fun pickFolder() {}
    fun reopen() {}
    fun pickPatch() {}
    fun setBaseUsePatch(on: Boolean) {}
    // Karakter
    fun setCharFilter(q: String) {}
    fun toggleChar(pl: String) {}
    fun openModel(m: ModelEntry) {}
    fun selectTex(name: String) {}
    fun setRegion(r: Region) {}
    fun setRecolour(r: Recolour) {}
    fun setTol(t: Int) {}
    fun applyRecolour() {}
    fun resetRecolour() {}
    fun exportTexPng() {}
    fun importTexPng() {}
    fun revertTex() {}
    fun setResSel(s: Pair<Int, Int>) {}
    fun applyResize() {}
    fun setSplit(size: Int, fill: Boolean) {}
    fun split() {}
    fun uvGuide() {}
    fun texInAllTex() {}
    fun selectMotion(key: String) {}
    fun setPlaying(on: Boolean) {}
    fun seek(f: Float) {}
    fun fitCamera() {}
    fun selectWeapons(value: String) {}
    fun setDebug(mode: Int) {}
    fun setBones(on: Boolean) {}
    fun showTab(tab: String) {}
    fun cycleSheet() {}
    fun setWepCostume(c: Int) {}
    fun setWepSrc(p: String) {}
    fun setWepDst(p: String) {}
    fun wepCheck() {}
    fun wepApply() {}
    // Semua Tekstur
    fun setAtFilter(f: TexFilter) {}
    fun atMore() {}
    fun atNeedThumb(row: Int) {}
    fun atDropThumb(row: Int) {}
    fun atSelect(row: Int) {}
    fun atClose() {}
    fun atSetZoom(z: String) {}
    fun atTap(x: Float, y: Float) {}
    fun atSetRecolour(r: Recolour, tol: Int) {}
    fun atApply() {}
    fun atReset() {}
    fun atExport() {}
    fun atImport() {}
    fun atRevert() {}
    fun atCheckCopies() {}
    fun atBackToChars() {}
    // Mod
    fun setStep(i: Int) {}
    fun next() {}
    fun back() {}
    fun setForm(f: ModForm) {}
    fun setTested(tag: String, on: Boolean) {}
    fun setBasesOnly(on: Boolean) {}
    fun previewFromChar() {}
    fun previewPick() {}
    fun previewClear() {}
    fun setTexMode(m: String) {}
    fun setHdBoth(on: Boolean) {}
    fun setHdMips(on: Boolean) {}
    fun check() {}
    fun exportPackage() {}
    fun exportRiivolution() {}
    fun exportDolphin() {}
    fun openPackage() {}
}
