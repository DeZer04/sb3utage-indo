// What the screens show (Compose state) and what they can ask for (StudioActions). The view model fills the state from
// the studio's worker thread; the screenshot tests fill it by hand and pass no-op actions.
package io.github.dezer04.sb3umodstudio.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import io.github.dezer04.sb3umodstudio.core.BaseInfo
import io.github.dezer04.sb3umodstudio.core.CharNote
import io.github.dezer04.sb3umodstudio.core.Draft
import io.github.dezer04.sb3umodstudio.core.DraftStore
import io.github.dezer04.sb3umodstudio.core.Expert
import io.github.dezer04.sb3umodstudio.core.FaceBox
import io.github.dezer04.sb3umodstudio.core.MoveSet
import io.github.dezer04.sb3umodstudio.core.studio.History
import io.github.dezer04.sb3umodstudio.core.studio.ChangeFile
import io.github.dezer04.sb3umodstudio.core.studio.ChangeRow
import io.github.dezer04.sb3umodstudio.core.studio.CharEntry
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
import io.github.dezer04.sb3umodstudio.core.studio.Recolour
import io.github.dezer04.sb3umodstudio.core.studio.Region
import io.github.dezer04.sb3umodstudio.core.studio.SoundHint
import io.github.dezer04.sb3umodstudio.core.studio.SoundParams
import io.github.dezer04.sb3umodstudio.core.studio.SoundRow
import io.github.dezer04.sb3umodstudio.core.studio.SoundWork
import io.github.dezer04.sb3umodstudio.core.studio.TexFilter

enum class Section(val label: String) { START("Mulai"), CHARS("Karakter"), MAKER("Buat"), ALLTEX("Tekstur"), MOD("Mod") }

class Toast(val id: Long, val text: String, val err: Boolean, val action: String? = null, val run: (() -> Unit)? = null)
class Confirm(val title: String, val text: String, val ok: String, val cancel: String, val onOk: () -> Unit, val onCancel: () -> Unit = {})

class TexRefUi(val name: String, val found: Boolean, val thumb: ImageBitmap?, val edited: Boolean)
class TexSelUi(val name: String, val header: String, val sizes: List<Pair<Int, Int>>, val w: Int, val h: Int, val palette: Boolean)
class MotionGroupUi(val label: String, val items: List<Pair<String, String>>)       // (key "k:index", label)
class ReportLine(val text: String, val kind: Char = ' ')                            // 'e' error, 'w' warning, 'k' ok, ' ' plain, 'm' muted

/** what is known about a chosen .glb for the open model */
class ImportUi(val info: String, val warnings: List<ImportWarning>, val ok: Boolean, val skinned: Boolean, val joints: List<Pair<Int, String>>, val materials: List<String>, val parts: List<Pair<String, String>>)
class LightUi(val parts: List<LightPart>, val hiddenTris: Int, val canDrop: Boolean, val canFit: Boolean)
/** a model with far more polygons than the original; path / member: where "Ringankan" opens it (null: only in the package) */
class HeavyUi(val name: String, val times: String, val ratio: String, val path: String?, val member: String)
/** the result of the mod check: a sentence, what is wrong with what to do about it, the heavy models, everything else folded */
class CheckUi(val kind: Char, val title: String, val text: String, val heavy: List<HeavyUi>, val details: List<String>, val advice: List<Pair<String, String>> = emptyList())

class AllTexDetailUi(val i: Int, val name: String, val info: String, val arc: String, val dolphin: String, val edited: String?, val copies: String,
                     val hasCopies: Boolean, val image: ImageBitmap?, val w: Int, val h: Int)

// ------------------------------------------------------------------------------------------------ Suara
/** a sound the mod replaces */
class SoundMod(val note: String, val size: Long, val seconds: Double)
class SoundOpenUi(val path: String, val title: String, val about: String, val music: Boolean, val unused: Boolean, val rule: String, val ready: Boolean)
class SoundSrcUi(val work: SoundWork, val peaks: FloatArray)
class SoundUi {
    // the list
    var kind by mutableStateOf("voice")               // voice / music / event
    var query by mutableStateOf("")
    var group by mutableStateOf("")
    var char by mutableStateOf<String?>(null)
    var rows by mutableStateOf<List<SoundRow>?>(null) // null: being read
    var groups by mutableStateOf<List<Pair<String, String>>>(listOf("" to "Semua"))
    var empty by mutableStateOf("")                   // why there is nothing in the list
    var list by mutableStateOf(LazyListState())       // where the list is scrolled to; a new list starts at its top
    val lengths = mutableStateMapOf<String, Double>()
    var mods by mutableStateOf<Map<String, SoundMod>>(emptyMap())
    // playing: "row:<path>", "orig", "mod", "result", "seam"
    var playing by mutableStateOf<String?>(null)
    var waiting by mutableStateOf<String?>(null)
    // one sound
    var open by mutableStateOf<SoundOpenUi?>(null)
    var orig by mutableStateOf<FloatArray?>(null)     // the drawing of the original
    var pick by mutableStateOf("")
    var pickErr by mutableStateOf(false)
    var micSettings by mutableStateOf(false)          // refused for good: only the phone's settings help
    var reading by mutableStateOf(false)
    var recording by mutableStateOf(false)
    var src by mutableStateOf<SoundSrcUi?>(null)
    var p by mutableStateOf<SoundParams?>(null)
    var hints by mutableStateOf<List<SoundHint>>(emptyList())
    var progress by mutableStateOf<Float?>(null)      // being encoded
}
/** what the Suara panel asks for */
interface SoundActions {
    fun setKind(k: String) {}
    fun setQuery(q: String) {}
    fun setGroup(g: String) {}
    fun playRow(path: String) {}
    fun open(path: String) {}
    fun close() {}
    fun playOriginal() {}
    fun playMod() {}
    fun playResult() {}
    fun playSeam() {}
    fun playFrom(sample: Int) {}
    /** the sample of the result that plays now, -1 when it is quiet */
    fun place(): Int = -1
    fun pickFile() {}
    fun record() {}
    fun openSettings() {}
    fun other() {}
    fun set(p: SoundParams) {}
    fun match() {}
    fun apply() {}
    fun cancel() {}
    fun revert() {}
}
private object NoSound : SoundActions

// ------------------------------------------------------------------------------------------------ Efek
/** an effect's small picture with the colours that stand for it (0xRRGGBB) */
class FxPic(val image: ImageBitmap, val dots: List<Int>)
class FxCardUi(val slot: Int, val name: String, val uses: String, val changed: Boolean, val off: Boolean)
/** elements of the same kind, picture and colour; color: 0xRRGGBB */
class FxLayerUi(val i: Int, val name: String, val what: String, val color: Int, val on: Boolean)
/** groups: (mask, label), empty when there is only one; size: percent, null when the game's code sets it; reach: what a size changes (all / some / none) */
class FxOpenUi(val slot: Int, val name: String, val uses: String, val changed: Boolean, val off: Boolean, val groups: List<Pair<Long, String>>, val size: Int?, val sameSize: Boolean, val reach: String,
               val layers: List<FxLayerUi>, val textures: List<String>)
/** the effect that may take the open one's place; pick: 0 = all of it, else one group */
class FxSwapUi(val char: String, val effects: List<Pair<Int, String>>, val slot: Int, val groups: List<Pair<Long, String>>, val pick: Long, val about: String)
class FxUi {
    var pl by mutableStateOf<String?>(null)
    var chars by mutableStateOf<List<Pair<String, String>>>(emptyList())
    var cards by mutableStateOf<List<FxCardUi>?>(null)       // null: being read
    var empty by mutableStateOf("")                          // why there is nothing in the list
    var count by mutableStateOf("")
    var list by mutableStateOf(LazyGridState())
    val pics = mutableStateMapOf<Int, FxPic>()
    var form by mutableStateOf(FxForm())
    // one effect
    var open by mutableStateOf<FxOpenUi?>(null)
    var big by mutableStateOf<ImageBitmap?>(null)
    var bigEmpty by mutableStateOf(false)                    // nothing of it is drawn
    var group by mutableStateOf(0L)                          // looked at: 0 = all
    var swap by mutableStateOf<FxSwapUi?>(null)
}
/** what the Efek panel asks for */
interface FxActions {
    fun setChar(pl: String) {}
    fun setForm(f: FxForm) {}
    fun resetForm() {}
    fun applyAll() {}
    /** a card comes into view / leaves it */
    fun need(slot: Int) {}
    fun drop(slot: Int) {}
    fun open(slot: Int) {}
    fun close() {}
    fun setGroup(mask: Long) {}
    fun apply() {}
    fun turn(on: Boolean) {}
    fun restore() {}
    fun resize(percent: Int) {}
    fun layerColour(i: Int, rgb: Int) {}
    fun showLayer(i: Int, on: Boolean) {}
    fun openSwap(on: Boolean) {}
    fun swapChar(pl: String) {}
    fun swapEffect(slot: Int) {}
    fun swapGroup(mask: Long) {}
    fun swap() {}
    fun texture(name: String) {}
}
private object NoFx : FxActions

// ------------------------------------------------------------------------------------------------ Buat Karakter
/** one colour choice, whatever it is for */
data class ToneUi(val on: Boolean, val hue: Double, val sat: Double, val light: Double)
class MakerUi {
    var shown by mutableStateOf(true)                                       // the beta switch in the help
    var list by mutableStateOf<List<DraftStore.Entry>?>(null)               // null: being read
    /** the character at work; null: the list of all */
    var d by mutableStateOf<Draft?>(null)
    var info by mutableStateOf<BaseInfo?>(null)
    var sums by mutableStateOf<Map<String, String>>(emptyMap())             // under each step's name
    var faces by mutableStateOf<Map<Int, ImageBitmap>>(emptyMap())
    var stage by mutableStateOf<String?>(null)                              // said on the stage instead of the model
    // look and weapon
    var parts by mutableStateOf<List<Pair<String, String>>>(emptyList())    // what has a colour of its own: key, name
    var ownColours by mutableStateOf(false)                                 // nothing of the general's is left to colour
    var wantModel by mutableStateOf(false)
    var wantWeapon by mutableStateOf(false)
    var modelInfo by mutableStateOf("")
    var weaponInfo by mutableStateOf("")
    var notes by mutableStateOf<List<CharNote>>(emptyList())                // about the player's own files
    // pictures as the game shows them
    var grid by mutableStateOf<ImageBitmap?>(null)
    var big by mutableStateOf<ImageBitmap?>(null)
    var bust by mutableStateOf<ImageBitmap?>(null)
    // strength, effects
    var now by mutableStateOf<Map<String, Int>>(emptyMap())
    var fxPics by mutableStateOf<Map<String, ImageBitmap>>(emptyMap())
    var fxOthers by mutableStateOf<List<Pair<Int, String>>>(emptyList())
    // check and save
    var check by mutableStateOf<List<CharNote>>(emptyList())
    var saved by mutableStateOf<Pair<String, Int>?>(null)                   // the file's name, its size in KB
}
/** what the Buat Karakter page asks for */
interface MakerActions {
    fun show(on: Boolean) {}
    fun create() {}
    fun open(key: String) {}
    fun delete(e: DraftStore.Entry) {}
    fun home() {}
    fun step(name: String) {}
    fun next(by: Int) {}
    fun setBase(base: Int) {}
    /** names, partner, where things are from: nothing else hangs on them */
    fun edit(f: (Draft) -> Draft) {}
    fun setColour(part: String, t: ToneUi) {}
    fun setWeaponColour(t: ToneUi) {}
    /** the shape of the body or the weapon: the general's or the player's own */
    fun shape(weapon: Boolean, own: Boolean) {}
    fun original(weapon: Boolean) {}
    fun pickFile(weapon: Boolean) {}
    fun dropFile(weapon: Boolean) {}
    fun addToBody(on: Boolean) {}
    fun bright(weapon: Boolean, on: Boolean) {}
    fun sheath(on: Boolean) {}
    fun pickPicture() {}
    fun photo() {}
    fun setFace(b: FaceBox) {}
    fun pickCrest() {}
    fun dropCrest() {}
    fun strength(what: String, v: String) {}
    fun expert(e: Expert) {}
    /** show: the skill to play on the stage */
    fun setMoves(m: MoveSet?, show: String? = null) {}
    fun fxAll(t: ToneUi) {}
    /** "all", "game", "own" or a general's number */
    fun fxGroup(group: String, choice: String) {}
    fun fxTone(group: String, t: ToneUi) {}
    fun shorten() {}
    fun save() {}
}
private object NoMaker : MakerActions

class UiState {
    val snd = SoundUi()
    val fx = FxUi()
    val maker = MakerUi()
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
    // Model 3D tab
    var m3dHeavy by mutableStateOf<String?>(null)
    var m3dBudget by mutableStateOf<List<Meter>>(emptyList())
    var m3dParts by mutableStateOf<List<ModelPart>>(emptyList())
    var m3dPicked by mutableStateOf("")
    var m3dResult by mutableStateOf("")
    var imp by mutableStateOf<ImportUi?>(null)
    var impForm by mutableStateOf(ImportForm())
    var impMode by mutableStateOf("move")             // move / turn / scale
    var impDrag by mutableStateOf(false)              // one finger on the 3D view moves the import
    var impPng by mutableStateOf<String?>(null)
    var light by mutableStateOf<LightUi?>(null)       // Ringankan is open
    var lightPart by mutableStateOf("*")
    var lightKeep by mutableStateOf(100)
    var lightDrop by mutableStateOf(false)
    var lightLines by mutableStateOf(false)
    var lightView by mutableStateOf<LightView?>(null)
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
    var check by mutableStateOf<CheckUi?>(null)
    var checkError by mutableStateOf("")
    var checked by mutableStateOf(false)
    var checkedSum by mutableStateOf("")                                            // the check's answer in the step box
    var exportNote by mutableStateOf<CheckUi?>(null)                                // heavy models / why it can't be sent, at Ekspor
    var sent by mutableStateOf<String?>(null)                                       // "Kirim ke Library": where the file is
    var modLog by mutableStateOf("")
}

/** what the screens ask for; every method has a no-op default (screenshot tests) */
interface StudioActions {
    val sound: SoundActions get() = NoSound
    val effects: FxActions get() = NoFx
    val maker: MakerActions get() = NoMaker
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
    // Model 3D
    fun exportGlb() {}
    fun flashPart(name: String) {}
    fun togglePart(name: String, hidden: Boolean) {}
    fun deletePart(name: String) {}
    /** choose a .glb; replace = the part it is meant for */
    fun pickGlb(replace: String?) {}
    fun setImport(f: ImportForm) {}
    fun setImportMode(mode: String, drag: Boolean) {}
    fun resetImport() {}
    fun pickImportPng() {}
    fun cancelImport() {}
    fun applyImport() {}
    fun openLight() {}
    fun closeLight() {}
    fun setLight(part: String, keep: Int, drop: Boolean) {}
    fun setLightLines(on: Boolean) {}
    fun holdLight(on: Boolean) {}
    fun fitLight() {}
    fun applyLight() {}
    /** from the mod check: open this model in Ringankan */
    fun lighten(path: String, rmd: String) {}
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
    fun sendToLibrary() {}
    fun openLibrary() {}
    fun exportRiivolution() {}
    fun exportDolphin() {}
    fun openPackage() {}
}
