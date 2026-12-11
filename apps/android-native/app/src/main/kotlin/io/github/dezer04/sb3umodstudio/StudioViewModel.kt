// The studio on the phone (studio.js, alltex.js, modwizard.js, shell.js wiring): opens the player's game, runs every
// studio operation on one worker thread (the core's Studio is single-threaded like the JS), shows the results in
// UiState, and talks to the 3D view and to the system pickers through the activity (Host).
package io.github.dezer04.sb3umodstudio

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.Game
import io.github.dezer04.sb3umodstudio.core.Gltf
import io.github.dezer04.sb3umodstudio.core.Rgba
import io.github.dezer04.sb3umodstudio.core.Tex
import io.github.dezer04.sb3umodstudio.core.Weapons
import io.github.dezer04.sb3umodstudio.core.gl.Hit
import io.github.dezer04.sb3umodstudio.core.studio.AllTex
import io.github.dezer04.sb3umodstudio.core.studio.BasePatch
import io.github.dezer04.sb3umodstudio.core.studio.ChangeRow
import io.github.dezer04.sb3umodstudio.core.studio.CharTex
import io.github.dezer04.sb3umodstudio.core.studio.Chars
import io.github.dezer04.sb3umodstudio.core.studio.Checked
import io.github.dezer04.sb3umodstudio.core.studio.ModForm
import io.github.dezer04.sb3umodstudio.core.studio.ModOptions
import io.github.dezer04.sb3umodstudio.core.studio.ModPackage
import io.github.dezer04.sb3umodstudio.core.studio.ModelEntry
import io.github.dezer04.sb3umodstudio.core.studio.MotionSet
import io.github.dezer04.sb3umodstudio.core.studio.OpenedModel
import io.github.dezer04.sb3umodstudio.core.studio.Recolour
import io.github.dezer04.sb3umodstudio.core.studio.Region
import io.github.dezer04.sb3umodstudio.core.studio.Studio
import io.github.dezer04.sb3umodstudio.core.studio.TexDetail
import io.github.dezer04.sb3umodstudio.core.studio.TexFilter
import io.github.dezer04.sb3umodstudio.core.studio.TexSel
import io.github.dezer04.sb3umodstudio.disc.DiscGame
import io.github.dezer04.sb3umodstudio.render.Images
import io.github.dezer04.sb3umodstudio.render.ModelView
import io.github.dezer04.sb3umodstudio.ui.AllTexDetailUi
import io.github.dezer04.sb3umodstudio.ui.Confirm
import io.github.dezer04.sb3umodstudio.ui.MotionGroupUi
import io.github.dezer04.sb3umodstudio.ui.ReportLine
import io.github.dezer04.sb3umodstudio.ui.Section
import io.github.dezer04.sb3umodstudio.ui.StudioActions
import io.github.dezer04.sb3umodstudio.ui.TexRefUi
import io.github.dezer04.sb3umodstudio.ui.TexSelUi
import io.github.dezer04.sb3umodstudio.ui.Toast
import io.github.dezer04.sb3umodstudio.ui.UiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** what the activity does for the studio: the system pickers and the browser */
interface Host {
    fun openDocument(mimes: Array<String>, cb: (Uri?) -> Unit)
    fun openTree(cb: (Uri?) -> Unit)
    fun createDocument(name: String, mime: String, cb: (Uri?) -> Unit)
    fun openUrl(url: String)
}

class StudioViewModel(app: Application) : AndroidViewModel(app), StudioActions {
    val ui = UiState()
    private val ctx: Context get() = getApplication()
    private val prefs = Prefs(app)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "studio").apply { isDaemon = true } }.asCoroutineDispatcher()
    var host: Host? = null

    /** textures in the 3D view: 512 px on phones with up to 4 GB RAM (the web's SMALL_GPU), else 1024 */
    private val maxView: Int = (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).let { am ->
        val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi); if (mi.totalMem <= 4_600_000_000L) 512 else 1024 }

    // ---------------------------------------------------------------------------------------------- the studio (worker thread)
    private var studio: Studio? = null
    private var allTex: AllTex? = null
    private var char: String? = null
    private var opened: OpenedModel? = null
    private var sel: TexSel? = null
    private var motionSets: List<MotionSet> = emptyList()
    private var detail: TexDetail? = null
    private var atWork: Rgba? = null
    private var checked: Checked? = null
    private var preview: ByteArray? = null
    private var charShot: Bitmap? = null
    private var basePatch: BasePatch? = null
    private var pendingPackage: Uri? = null

    init {
        ui.theme = prefs.theme
        ui.form = prefs.form; ui.tested = prefs.tested; ui.basesOnly = prefs.basesOnly
        ui.baseUsePatch = prefs.usePatch
        ui.reopenName = prefs.last?.takeIf { l -> ctx.contentResolver.persistedUriPermissions.any { it.uri.toString() == l.uri && it.isReadPermission } }?.name
        ui.smallScreenRam = maxView == 512
        // the base .patch chosen earlier (its Uri permission persisted)
        prefs.patchUri?.let { u -> viewModelScope.launch(worker) { try { setPatch(Uri.parse(u), prefs.patchName, quiet = true) } catch (e: Exception) { Log.w(TAG, "patch", e) } } }
        renderBaseTags()
    }

    // ---------------------------------------------------------------------------------------------- the 3D view
    private var view: ModelView? = null
    /** the GL view, made once (application context) and moved between compositions */
    fun viewer(): ModelView = view ?: ModelView(ctx) { x, y -> onTap(x, y) }.also { v ->
        view = v
        var queued = false
        v.renderer.onFrame = { f -> if (!queued) { queued = true; main.post { queued = false; ui.frame = f.toFloat() } } }
        v.renderer.onError = { m -> toast("Galat tampilan 3D: $m", err = true) }
    }
    private val renderer get() = viewer().renderer
    init { viewer() }               // the GL view is made on the main thread

    // ---------------------------------------------------------------------------------------------- operations
    private var busyN = 0
    private fun busyStart(t: String): () -> Unit {
        busyN++; setBusy(t)
        return { if (--busyN <= 0) { busyN = 0; ui.busy = null; ui.startProgress = null } }
    }
    private fun setBusy(t: String) { if (ui.section == Section.START) ui.startProgress = t; ui.busy = t }
    /** busy text from the worker */
    private fun progress(t: String) = main.post { if (busyN > 0) setBusy(t) }
    private suspend fun <T> onMain(f: () -> T): T = withContext(Dispatchers.Main) { f() }

    /** one studio operation on the worker: busy text, errors as toasts ("Galat"), the change list redrawn after */
    private fun op(busy: String? = null, errPrefix: String = "", onError: ((Throwable) -> Unit)? = null, block: suspend () -> Unit): Job = viewModelScope.launch {
        val done = busy?.let { busyStart(it) }
        try { withContext(worker) { block() } }
        catch (e: CancellationException) { throw e }
        catch (e: Throwable) {
            Log.w(TAG, "op", e)
            if (onError != null) onError(e) else toastErr(e, errPrefix)
        } finally {
            done?.invoke()
            try { withContext(worker) { publish() } } catch (e: Throwable) { Log.w(TAG, "publish", e) }
        }
    }

    /** the change list, history, badges, edited markers */
    private suspend fun publish() {
        val s = studio ?: return
        val files = s.changeRows(); val h = s.history
        val items = h.items(); val edited = s.edits.keys.toSet() + s.hd.values.map { it.path }
        val atEd = allTex?.index?.let { ix -> HashSet<Int>().also { set -> for (k in s.hd.keys) { val a = k.substringBefore('|'); val n = k.substringAfter('|')
            ix.rows.indices.step(4).forEach { o -> if (ix.names[ix.rows[o + 1]] == n && ix.arcs[ix.rows[o]] == a) set.add(o / 4) } } } } ?: emptySet<Int>()
        onMain {
            ui.changes = files; ui.history = items
            ui.editFiles = files.size; ui.changeCount = files.sumOf { maxOf(1, it.rows.size) }
            ui.canUndo = h.canUndo; ui.canRedo = h.canRedo
            ui.undoLabel = h.undo.lastOrNull()?.label ?: ""; ui.redoLabel = h.redo.lastOrNull()?.label ?: ""
            ui.editedPaths = edited; ui.atEdited = atEd
            ui.checked = checked != null && checked!!.stamp == ModPackage.stamp(s, ui.form, options())
        }
    }

    // ---------------------------------------------------------------------------------------------- toasts, status
    private val toastId = AtomicLong()
    fun toast(text: String, err: Boolean = false, action: String? = null, run: (() -> Unit)? = null) = main.post {
        ui.toasts.removeAll { it.text == text }
        val t = Toast(toastId.incrementAndGet(), text, err, action, run)
        ui.toasts.add(t)
        while (ui.toasts.size > 3) ui.toasts.removeAt(0)
        if (err) { ui.status = text; ui.statusErr = true }
        viewModelScope.launch { delay(if (err) 9000 else 4500); ui.toasts.remove(t) }
    }
    private fun toastErr(e: Throwable, prefix: String = "") {
        val m = e.message ?: e.toString()
        if (e is IllegalArgumentException || e is java.io.IOException) toast((if (prefix.isNotEmpty()) "$prefix: " else "") + m, err = true)
        else { toast("Galat: $m", err = true) }
    }
    private fun status(t: String) = main.post { ui.status = t; ui.statusErr = false }
    private fun afterEditToast(what: String) = toast("$what · masuk ke mod.", action = "Lihat") { ui.drawerOpen = true }
    override fun dismissToast(t: Toast) { ui.toasts.remove(t) }

    // ---------------------------------------------------------------------------------------------- shell
    override fun go(s: Section) {
        if (s != Section.START && studio == null) { toast("Buka file game dulu."); ui.section = Section.START; return }
        val from = ui.section
        viewModelScope.launch {
            if (from == Section.CHARS && s != Section.CHARS && opened != null) shootChar()
            ui.section = s
            when (s) {
                Section.ALLTEX -> enterAllTex()
                Section.MOD -> enterMod()
                else -> {}
            }
        }
    }
    /** a picture of the character view for the mod preview, taken while the view is still on screen */
    private suspend fun shootChar() {
        val d = CompletableDeferred<Bitmap?>()
        renderer.snapshot { d.complete(it) }
        withTimeoutOrNull(700) { d.await() }?.let { charShot = it }
    }
    override fun cycleTheme() { val next = when (ui.theme) { "" -> "light"; "light" -> "dark"; else -> "" }; ui.theme = next; prefs.theme = next }
    override fun openLink(url: String) { host?.openUrl(url) }

    // ---------------------------------------------------------------------------------------------- undo / redo
    override fun undo() = histStep("undo")
    override fun redo() = histStep("redo")
    private fun histStep(how: String) {
        val s = studio
        if (s == null || (how == "undo" && !s.history.canUndo) || (how == "redo" && !s.history.canRedo)) {
            toast(if (how == "undo") "Tidak ada yang bisa diurungkan." else "Tidak ada yang bisa diulangi."); return
        }
        op("Memperbarui tampilan…") {
            val e = if (how == "undo") s.history.undo() else s.history.redo()
            if (e != null) { afterRestore(e.paths); toast("${if (how == "undo") "Diurungkan" else "Diulangi"}: ${e.label}") }
        }
    }
    override fun gotoHistory(n: Int) { val s = studio ?: return; op("Memperbarui tampilan…") { afterRestore(s.history.goto(n)) } }
    override fun revert(path: String, row: ChangeRow?) { val s = studio ?: return; op { val t = s.revertChange(path, row); afterRestore(setOf(path)); toast(t) } }

    /** the views after the edits changed under them (undo, redo, revert, an opened package) */
    private suspend fun afterRestore(paths: Set<String>) {
        checked = null
        val m = opened
        if (m != null && (m.path in paths || m.refs.any { it.path in paths })) {
            val selName = sel?.ref?.name
            loadModel(ModelEntry(m.path, m.rmd), keepTab = true)
            if (selName != null) opened?.refs?.firstOrNull { it.name == selName && it.path != null }?.let { selectTexNow(it.name) }
        }
        allTex?.forget(paths)
        detail?.let { d -> if (d.arc in paths) atSelectNow(d.i) }
        onMain { for (i in ui.atThumbs.keys.toList()) { val a = allTex ?: break; if (a.arcOf(i) in paths) ui.atThumbs.remove(i) } }
    }

    // ---------------------------------------------------------------------------------------------- opening the game
    override fun pickDisc() = keepEdits { host?.openDocument(arrayOf("*/*")) { u -> if (u != null) openGameUri(u, "disc") } }
    override fun pickFolder() = keepEdits { host?.openTree { u -> if (u != null) openGameUri(u, "folder") } }
    override fun reopen() = keepEdits {
        val l = prefs.last ?: return@keepEdits
        if (ctx.contentResolver.persistedUriPermissions.none { it.uri.toString() == l.uri }) { ui.startMsg = "Tidak bisa dibuka lagi: izin akses hilang. Pilih file atau folder lagi."; ui.startErr = true; return@keepEdits }
        openGameUri(Uri.parse(l.uri), l.kind)
    }
    /** another game replaces the studio and its edits: ask first when the mod holds edits (as leaving the app does) */
    private fun keepEdits(then: () -> Unit) {
        if (studio?.hasEdits != true) { then(); return }
        ui.confirm = Confirm("Buka game lain?", "Perubahan yang belum diekspor akan hilang. Ekspor dulu di bagian Mod bila ingin menyimpannya.", "Buka game lain", "Batal", onOk = then)
    }
    private fun displayName(u: Uri): String = try {
        ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) { null } ?: u.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "game"

    private fun openGameUri(u: Uri, kind: String) {
        try { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { Log.w(TAG, "persist", e) }
        ui.startMsg = ""; ui.startErr = false
        op(null, onError = { e -> main.post { ui.startMsg = e.message ?: e.toString(); ui.startErr = true; ui.startProgress = null } }) {
            val label = if (kind == "folder") (u.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/') ?: "folder") else displayName(u)
            onMain { ui.startProgress = "Membaca $label…"; ui.busy = ui.startProgress }
            try {
                val g: Game = if (kind == "folder") SafFolderGame(ctx, u, label) else DiscGame.open(ctx, u, label)
                try { g.validate() } catch (e: Exception) { g.close(); throw e }
                studio?.game?.close()
                val s = Studio(g); s.base = if (ui.baseUsePatch) basePatch else null
                studio = s; allTex = AllTex(s)
                char = null; opened = null; sel = null; motionSets = emptyList(); detail = null; checked = null; charShot = null
                val chars = Chars.list(s)
                prefs.last = Prefs.Last(u.toString(), kind, label)
                renderer.clearModel()
                onMain {
                    ui.hasGame = true; ui.gameName = g.displayName; ui.gameDetail = label
                    ui.chars = chars; ui.openChars.clear(); ui.groups.clear(); ui.model = null; ui.modelLabel = ""; ui.viewMsg = "Pilih karakter, lalu modelnya."
                    ui.texRefs = emptyList(); ui.tex = null; ui.motionGroups = emptyList(); ui.motionKey = ""; ui.motionLabel = "Pose diam"; ui.weaponChoices = emptyList(); ui.wepInfo = ""
                    ui.wepSlots = emptyList(); ui.wepReport = emptyList(); ui.atRows = IntArray(0); ui.atShown = 0; ui.atThumbs.clear(); ui.atDetail = null; ui.atCount = ""
                    ui.reopenName = label; ui.panelTab = "chars"; ui.sheet = "half"
                    ui.section = Section.CHARS; ui.startProgress = null; ui.busy = null
                }
                status("Game dibuka: ${g.displayName}.")
                g.originalWarning?.let { toast(it, err = true) }
                pendingPackage?.let { p -> pendingPackage = null; openPackageNow(p) }
            } finally { onMain { ui.startProgress = null; ui.busy = null } }
        }
    }

    // ---------------------------------------------------------------------------------------------- base (JP / JP + patch)
    override fun pickPatch() {
        host?.openDocument(arrayOf("*/*")) { u ->
            if (u == null) return@openDocument
            try { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { Log.w(TAG, "persist", e) }
            op("Membaca patch…") { setPatch(u, displayName(u), quiet = false) }
        }
    }
    private suspend fun setPatch(u: Uri, name: String, quiet: Boolean) {
        val bp = try {
            BasePatch.open(name) { ctx.contentResolver.openInputStream(u) ?: throw java.io.IOException("File .patch tidak bisa dibuka.") }
        } catch (e: Exception) {
            basePatch = null; prefs.patchUri = null
            onMain { ui.basePatchLabel = "Belum ada file .patch." }
            if (!quiet) throw e; return
        }
        basePatch = bp; prefs.patchUri = u.toString(); prefs.patchName = name
        if (!quiet) { prefs.usePatch = true; onMain { ui.baseUsePatch = true } }
        baseChanged()
        if (!quiet) toast("Base: JP + ${bp.label}.")
    }
    override fun setBaseUsePatch(on: Boolean) { ui.baseUsePatch = on; prefs.usePatch = on; op { baseChanged() } }
    private suspend fun baseChanged() {
        val use = ui.baseUsePatch && basePatch != null
        studio?.base = if (use) basePatch else null
        checked = null
        val bp = basePatch
        onMain {
            ui.baseLabel = if (use) "JP + ${bp!!.id} ${bp.version}" else "JP asli"
            ui.basePatchLabel = if (bp != null) "${bp.fileName} (${bp.label})" else "Belum ada file .patch."
            if (!use) ui.hdBoth = false
        }
        renderBaseTags()
    }
    private fun renderBaseTags() = main.post { ui.baseTags = ModPackage.baseTags(if (ui.baseUsePatch) basePatch else null, prefs.testedExtra) }

    // ---------------------------------------------------------------------------------------------- Karakter
    override fun setCharFilter(q: String) { ui.charFilter = q }
    override fun toggleChar(pl: String) {
        val s = studio ?: return
        if (pl in ui.openChars) { ui.openChars.remove(pl); return }
        ui.openChars.add(pl); char = pl; ui.groupErr.remove(pl)
        if (ui.groups[pl] == null) ui.groups.remove(pl)
        op {
            try { val g = Chars.groups(s, pl); onMain { ui.groups[pl] = g } }
            catch (e: Exception) { onMain { ui.groupErr[pl] = e.message ?: e.toString() } }
            refreshWeaponTab()
        }
    }

    override fun openModel(m: ModelEntry) {
        op("Membuka ${m.label}…", onError = { e -> main.post { ui.viewMsg = "Gagal membuka model: ${e.message}" } }) { loadModel(m, keepTab = false) }
    }
    private suspend fun loadModel(m: ModelEntry, keepTab: Boolean) {
        val s = studio ?: return
        Regex("/player/(pl\\d{3})/").find(m.path)?.let { char = it.groupValues[1] }
        val om = Chars.open(s, m.path, m.rmd, char, maxView)
        opened = om; sel = null
        renderer.setModel(om.model, om.texMap)
        val refs = refsUi(s, om)
        // weapons in hand (single-costume characters keep them in the model ARC)
        val (choices, first) = Chars.weaponChoices(s, char, m.path, om.model)
        // motions
        motionSets = Chars.motions(s, char, m.path, m.rmd, om.model)
        val groups = motionSets.mapIndexed { k, ms -> MotionGroupUi(ms.label, ms.motions.map { (r, l) -> "$k:${r.index}" to l }) }
        onMain {
            ui.model = m; ui.modelLabel = om.label; ui.viewMsg = null; ui.texRefs = refs; ui.tex = null; ui.splitInfo = ""
            ui.weaponChoices = choices.map { it.value to it.label }; ui.weaponSel = first; ui.wepInfo = ""
            ui.motionGroups = groups; ui.motionKey = ""; ui.motionLabel = "Pose diam"; ui.playing = false; ui.frame = 0f; ui.frames = 1f
            if (!keepTab) { ui.panelTab = "tex"; ui.sheet = "half" }
        }
        renderer.setMotion(null); renderer.playing = false
        showWeaponsNow(first)
        groups.firstOrNull()?.items?.firstOrNull()?.let { selectMotionNow(it.first) }
    }
    private fun refsUi(s: Studio, om: OpenedModel) = om.refs.map { r ->
        val t = om.texMap[r.name]
        TexRefUi(r.name, r.path != null, t?.let { Pictures.thumb(it.rgba, it.w, it.h, 96) }, CharTex.isEdited(s, r))
    }

    // weapons in hand
    override fun selectWeapons(value: String) { ui.weaponSel = value; op { showWeaponsNow(value) } }
    private suspend fun showWeaponsNow(arcPath: String) {
        val s = studio ?: return; val om = opened ?: return
        renderer.removeAttachments()
        if (arcPath.isEmpty()) { onMain { ui.wepInfo = "" }; return }
        val w = Chars.weaponsInHand(s, arcPath, om.model, char, maxView)
        for (p in w.plan) renderer.addAttachment(p.m.model, w.textures[p.m.tag as String] ?: emptyMap(), p.attach)
        onMain { ui.wepInfo = w.info }
    }

    // motions
    override fun selectMotion(key: String) { op { selectMotionNow(key) } }
    private suspend fun selectMotionNow(key: String) {
        if (key.isEmpty()) { renderer.setMotion(null); renderer.playing = false; onMain { ui.motionKey = ""; ui.motionLabel = "Pose diam"; ui.playing = false; ui.frames = 1f; ui.frame = 0f }; return }
        val (k, idx) = key.split(':').map { it.toInt() }
        val ms = motionSets.getOrNull(k) ?: return
        val (ref, label) = ms.motions.firstOrNull { it.first.index == idx } ?: return
        val motion = Chars.readMotion(ms, ref)
        renderer.setMotion(motion); renderer.playing = true
        onMain { ui.motionKey = key; ui.motionLabel = label; ui.frames = maxOf(1f, (motion.frames - 1).toFloat()); ui.frame = 0f; ui.playing = true }
        view?.requestRender()
    }
    override fun setPlaying(on: Boolean) { if (ui.motionKey.isEmpty()) return; ui.playing = on; renderer.playing = on; view?.requestRender() }
    override fun seek(f: Float) { setPlaying(false); ui.frame = f; renderer.seek(f.toDouble()) }
    override fun fitCamera() = renderer.fit()
    override fun setDebug(mode: Int) { ui.debugMode = mode; renderer.debugMode = mode; view?.requestRender() }
    override fun setBones(on: Boolean) { ui.bones = on; renderer.showBones = on; view?.requestRender() }
    override fun showTab(tab: String) { ui.panelTab = tab; if (ui.sheet == "peek") ui.sheet = "half"; if (tab == "wep") op { refreshWeaponTab() } }
    override fun cycleSheet() { ui.sheet = when (ui.sheet) { "peek" -> "half"; "half" -> "full"; else -> "peek" } }

    // textures
    override fun selectTex(name: String) { op("Membaca tekstur…", "Gagal membaca tekstur") { selectTexNow(name) } }
    private suspend fun selectTexNow(name: String) {
        val om = opened ?: return
        val ref = om.refs.firstOrNull { it.name == name && it.path != null } ?: return
        val T = CharTex.select(studio!!, ref)
        sel = T
        onMain { ui.recolour = Recolour(); ui.resSel = null }
        regionChangedNow()
        texUi()
        val draws = om.drawsUsing(name).map { it.index }.toSet()
        renderer.highlight(draws)
        viewModelScope.launch { delay(900); renderer.highlight(emptySet()) }
    }
    private suspend fun texUi() {
        val T = sel ?: return; val om = opened ?: return
        val sizes = CharTex.sizes(T)
        val ri = CharTex.sizeInfo(T, om, T.w, T.h)
        val refs = refsUi(studio!!, om)
        onMain {
            ui.tex = TexSelUi(T.ref.name, T.header, sizes, T.w, T.h, T.isPalette); ui.resSel = T.w to T.h; ui.resInfo = ri; ui.texRefs = refs
            ui.regionInfo = T.regionInfo
        }
    }
    override fun setRegion(r: Region) { ui.region = r; op { regionChangedNow() } }
    private suspend fun regionChangedNow() { sel?.let { CharTex.clearPicks(it) }; updateMaskNow() }
    private suspend fun updateMaskNow() {
        val T = sel ?: return; val om = opened ?: return
        CharTex.updateMask(T, ui.region, om, ui.tol)
        onMain { ui.regionInfo = T.regionInfo }
        showPreview()
    }
    private var previewJob: Job? = null
    private var previewDirty = false
    override fun setRecolour(r: Recolour) { ui.recolour = r; schedulePreview() }
    override fun setTol(t: Int) { ui.tol = t; op { updateMaskNow() } }
    /** one preview at a time; a slider change that comes while one is drawn starts one more after it (the last value shows) */
    private fun schedulePreview() {
        previewDirty = true
        if (previewJob?.isActive == true) return
        previewJob = viewModelScope.launch { while (previewDirty) { previewDirty = false; delay(40); withContext(worker) { showPreview() } } }
    }
    /** the sliders' picture on the model (downscaled like the view's textures) */
    private fun showPreview() {
        val T = sel ?: return
        showWork(CharTex.preview(T, ui.recolour), T.w, T.h)
    }
    private fun showWork(rgba: ByteArray, w0: Int, h0: Int) {
        val T = sel ?: return
        var img = rgba; var w = w0; var h = h0
        while (maxOf(w, h) > maxView) { img = Tex.downsample(img, w, h); w = maxOf(1, w shr 1); h = maxOf(1, h shr 1) }
        renderer.updateTexture(T.ref.name, Rgba(img, w, h))
    }
    override fun applyRecolour() {
        val s = studio ?: return; val T = sel ?: return
        op("Menyandikan tekstur (CMPR + mip)…", "Gagal") {
            val label = CharTex.applyRecolour(s, T, ui.recolour, ui.region) { i, n -> progress("Menyandikan mip ${i + 1}/$n…") }
            onMain { ui.recolour = Recolour() }
            afterTexCommit(label)
        }
    }
    private suspend fun afterTexCommit(label: String) {
        val T = sel ?: return
        checked = null
        showWork(T.orig, T.w, T.h)
        texUi()
        afterEditToast(label)
    }
    override fun resetRecolour() { ui.recolour = Recolour(); op { sel?.let { CharTex.clearPicks(it) }; updateMaskNow() } }
    override fun exportTexPng() {
        val T = sel ?: return
        val r = ui.recolour
        op("Menyiapkan PNG…") { save("${T.ref.name}.png", "image/png", Gltf.encodePng(if (r.neutral) T.orig else CharTex.preview(T, r), T.w, T.h)) }
    }
    override fun importTexPng() {
        val T = sel ?: return
        host?.openDocument(arrayOf("image/*")) { u -> if (u != null) op("Membaca gambar…", "Gambar tidak bisa dibaca") {
            val name = displayName(u)
            val bytes = ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() }
            val img = Images.decode(bytes)
            val pow2 = { v: Int -> v in 8..1024 && (v and (v - 1)) == 0 }
            fun commit(r: Rgba) = op("Menyandikan tekstur (CMPR + mip)…", "Gagal") {
                val label = CharTex.commit(studio!!, T, r.rgba, r.w, r.h, "impor $name (${r.w}×${r.h})") { i, n -> progress("Menyandikan mip ${i + 1}/$n…") }
                afterTexCommit(label)
            }
            val resized = { Rgba(Images.resizeFiltered(img.rgba, img.w, img.h, T.w, T.h), T.w, T.h) }
            if (img.w == T.w && img.h == T.h) commit(img)
            else if (pow2(img.w) && pow2(img.h)) onMain {
                ui.confirm = Confirm("Ukuran berbeda", "Gambar ${img.w}×${img.h}, tekstur asli ${T.w}×${T.h}. Pakai ukuran baru?", "Pakai ukuran baru", "Ubah ke ${T.w}×${T.h}",
                    onOk = { commit(img) }, onCancel = { commit(resized()) })
            } else commit(resized())
        } }
    }
    override fun revertTex() {
        val s = studio ?: return; val T = sel ?: return
        op {
            if (!CharTex.revert(s, T)) return@op
            checked = null
            selectTexNow(T.ref.name)
            sel?.let { showWork(it.orig, it.w, it.h) }
            toast("${T.ref.name} dikembalikan.")
        }
    }
    override fun setResSel(s: Pair<Int, Int>) {
        ui.resSel = s
        op { val T = sel ?: return@op; val om = opened ?: return@op; val t = CharTex.sizeInfo(T, om, s.first, s.second); onMain { ui.resInfo = t } }
    }
    override fun applyResize() {
        val T = sel ?: return; val (w, h) = ui.resSel ?: return
        if (w == T.w && h == T.h) return
        op("Menyandikan tekstur (CMPR + mip)…", "Gagal") {
            val img = Images.resizeFiltered(T.orig, T.w, T.h, w, h)
            val label = CharTex.commit(studio!!, T, img, w, h, "ukuran ${T.w}×${T.h} → ${w}×${h}") { i, n -> progress("Menyandikan mip ${i + 1}/$n…") }
            afterTexCommit(label)
        }
    }
    override fun setSplit(size: Int, fill: Boolean) { ui.splitSize = size; ui.splitFill = fill }
    override fun split() {
        val s = studio ?: return; val T = sel; val om = opened ?: return
        if (T == null) { toast("Pilih \"Material yang dipilih\" atau \"Pulau UV\", lalu ketuk bagian di model dulu."); return }
        op("Membuat tekstur sendiri untuk bagian ini…", "Tidak bisa dipisahkan") {
            val r = CharTex.split(s, om, T, ui.region, ui.splitSize, ui.splitFill)
            checked = null
            loadModel(ModelEntry(om.path, om.rmd), keepTab = true)
            selectTexNow(r.newTex)
            onMain { ui.splitInfo = r.info; ui.panelTab = "tex" }
            afterEditToast(r.toast)
        }
    }
    override fun uvGuide() {
        val T = sel ?: return; val om = opened ?: return
        op { save("${T.ref.name}_uv.png", "image/png", Pictures.uvGuidePng(CharTex.uvGuide(T, om), T.w, T.h)) }
    }

    /** a tap on the model: its texture is selected; in a region mode the part / island / colour is picked */
    private fun onTap(x: Float, y: Float) {
        if (opened == null) return
        renderer.pick(x, y) { hit -> if (hit != null) main.post { op { onPick(hit) } } }
    }
    private suspend fun onPick(hit: Hit) {
        val om = opened ?: return
        val d = om.draws.getOrNull(hit.draw) ?: return
        var T = sel
        if (T == null || !d.uses(T.ref.name)) {
            // the part uses another texture: select its colour texture first
            val nm = d.baseTex ?: return
            if (om.refs.none { it.name == nm && it.path != null }) return
            selectTexNow(nm); onMain { ui.panelTab = "tex"; if (ui.sheet == "peek") ui.sheet = "half" }
            T = sel ?: return
            if (ui.region == Region.ALL) return
        }
        if (CharTex.pick(T, ui.region, om, hit)) updateMaskNow()
    }

    // Senjata tab
    private suspend fun refreshWeaponTab() {
        val s = studio ?: return; val pl = char ?: return
        val slots = Weapons.weaponSlots(s.game, pl).filter { it.costume == ui.wepCostume }
        val opts = slots.map { it.path to "Set ${it.set} (${it.path.substringAfterLast('/')})" }
        onMain {
            ui.wepSlots = opts
            if (opts.none { it.first == ui.wepSrc }) ui.wepSrc = opts.firstOrNull()?.first ?: ""
            if (opts.none { it.first == ui.wepDst }) ui.wepDst = opts.firstOrNull()?.first ?: ""
            if (ui.wepSrc == ui.wepDst && opts.size > 1) ui.wepSrc = opts[1].first
            ui.wepReport = listOf(ReportLine("${Chars.name(pl)}: ${slots.size} slot.", 'm'))
        }
    }
    override fun setWepCostume(c: Int) { ui.wepCostume = c; op { refreshWeaponTab() } }
    override fun setWepSrc(p: String) { ui.wepSrc = p }
    override fun setWepDst(p: String) { ui.wepDst = p }
    private suspend fun wepPlan(): Weapons.SwapPlan? {
        val s = studio ?: return null; val pl = char ?: return null
        val src = ui.wepSrc; val dst = ui.wepDst
        if (src.isEmpty() || dst.isEmpty()) return null
        if (src == dst) { onMain { ui.wepReport = listOf(ReportLine("Pilih set dan slot yang berbeda.", 'e')) }; return null }
        val plan = CharTex.swapPlan(s, pl, src, dst)
        val lines = plan.errors.map { ReportLine(it, 'e') } + plan.mapping.map { ReportLine("${it.first} → ${it.second}") } + plan.warnings.map { ReportLine(it, 'w') }
        onMain { ui.wepReport = lines.ifEmpty { listOf(ReportLine("-", 'm')) } }
        return plan
    }
    override fun wepCheck() { op { wepPlan() } }
    override fun wepApply() {
        val s = studio ?: return
        op {
            val plan = wepPlan() ?: return@op
            val src = ui.wepSrc; val dst = ui.wepDst
            val label = CharTex.applySwap(s, src, dst, plan) ?: return@op
            checked = null
            plan.arc?.members?.firstOrNull { it.type == ArcTypes.RMD }?.let { loadModel(ModelEntry(dst, it.name), keepTab = true) }
            afterEditToast(label)
        }
    }

    // ---------------------------------------------------------------------------------------------- Semua Tekstur
    private fun enterAllTex() {
        val a = allTex ?: return
        if (a.index != null) return
        op("Mengindeks semua tekstur di disc…", "Gagal mengindeks") {
            a.open(File(ctx.filesDir, "texindex").apply { mkdirs() }) { i, n -> progress("Mengindeks tabel ARC… $i/$n") }
            val cats = io.github.dezer04.sb3umodstudio.core.TexIndex.CATEGORIES.mapIndexedNotNull { k, c -> a.catCount[k]?.let { n -> k to "${c.second} (${AllTex.num(n)})" } }
            onMain { ui.atCats = cats; ui.atFolders = a.folders.toList(); ui.atTotal = a.index!!.count; ui.atCount = a.countText }
            filterNow(ui.atFilter)
        }
    }
    private var filterJob: Job? = null
    override fun setAtFilter(f: TexFilter) {
        val old = ui.atFilter; ui.atFilter = f
        filterJob?.cancel()
        filterJob = viewModelScope.launch { if (f.q != old.q) delay(250); withContext(worker) { filterNow(f) } }
    }
    private suspend fun filterNow(f: TexFilter) {
        val a = allTex ?: return
        if (a.index == null) return
        val r = a.filter(f)
        onMain { ui.atRows = r.rows; ui.atShown = minOf(PAGE, r.rows.size); if (f.cat >= 0) ui.atGroups = r.groups }
    }
    override fun atMore() { ui.atShown = minOf(ui.atRows.size, ui.atShown + PAGE) }
    private val thumbPending = HashSet<Int>()                                            // main thread
    private val thumbWanted: MutableSet<Int> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    override fun atNeedThumb(row: Int) {
        val a = allTex ?: return
        if (ui.atNames[row] == null) ui.atNames[row] = a.nameOf(row).substringAfterLast('\\') to a.arcOf(row).removePrefix("nativeWii/")
        thumbWanted.add(row)
        if (ui.atThumbs.containsKey(row) || !thumbPending.add(row)) return
        viewModelScope.launch(worker) {
            // scrolled away before its turn: skip (each thumbnail may read a whole ARC from the disc)
            val img = if (row in thumbWanted) a.thumb(row)?.let { Pictures.thumb(it.rgba, it.w, it.h, 96) } else null
            onMain { thumbPending.remove(row); if (img != null) ui.atThumbs[row] = img }
        }
    }
    override fun atDropThumb(row: Int) { thumbWanted.remove(row) }
    override fun atSelect(row: Int) { op("Membaca tekstur…", "Gagal membaca tekstur") { atSelectNow(row) } }
    private suspend fun atSelectNow(row: Int) {
        val a = allTex ?: return
        val d = a.select(row)
        detail = d; atWork = null
        onMain { ui.atRecolour = Recolour(); ui.atPickInfo = "Seluruh tekstur (ketuk gambar untuk memilih warna yang mirip saja)." }
        showDetail(d, d.img, a.copiesText(d))
    }
    private suspend fun showDetail(d: TexDetail, img: Rgba, copies: String? = null) {
        val bmp = Pictures.image(img.rgba, img.w, img.h)
        onMain {
            ui.atDetail = AllTexDetailUi(d.i, d.short, d.info, d.arc, d.dolphin, d.edited, copies ?: ui.atDetail?.copies ?: "", d.copies.isNotEmpty(), bmp, img.w, img.h)
        }
    }
    override fun atClose() { ui.atDetail = null; detail = null; atWork = null }
    override fun atSetZoom(z: String) { ui.atZoom = z }
    override fun atTap(x: Float, y: Float) {
        val d = detail ?: return
        op {
            val px = minOf(d.img.w - 1, maxOf(0, (x * d.img.w).toInt())); val py = minOf(d.img.h - 1, maxOf(0, (y * d.img.h).toInt())); val o = (py * d.img.w + px) * 4
            d.pick = intArrayOf(d.img.rgba[o].toInt() and 255, d.img.rgba[o + 1].toInt() and 255, d.img.rgba[o + 2].toInt() and 255)
            onMain { ui.atPickInfo = "Warna mirip rgb(${d.pick!!.joinToString(", ")}) saja." }
            atPreviewNow()
        }
    }
    private var atJob: Job? = null
    private var atDirty = false
    override fun atSetRecolour(r: Recolour, tol: Int) {
        ui.atRecolour = r; ui.atTol = tol
        atDirty = true
        if (atJob?.isActive == true) return
        atJob = viewModelScope.launch { while (atDirty) { atDirty = false; delay(60); withContext(worker) { atPreviewNow() } } }
    }
    private suspend fun atPreviewNow() {
        val a = allTex ?: return; val d = detail ?: return
        val w = a.preview(d, ui.atRecolour, ui.atTol)
        atWork = w
        showDetail(d, w)
    }
    override fun atApply() {
        val a = allTex ?: return; val d = detail ?: return
        if (atWork == null) return
        op("Menyandikan tekstur…", "Gagal") {
            val label = a.applyRecolour(d, ui.atRecolour, ui.atTol)
            afterAtCommit(d, label)
        }
    }
    private suspend fun afterAtCommit(d: TexDetail, label: String) {
        checked = null
        onMain { ui.atThumbs.remove(d.i) }
        atSelectNow(d.i)
        afterEditToast(label)
    }
    override fun atReset() { ui.atRecolour = Recolour(); val d = detail ?: return; d.pick = null; atWork = null
        ui.atPickInfo = "Seluruh tekstur (ketuk gambar untuk memilih warna yang mirip saja)."; op { showDetail(d, d.img) } }
    override fun atExport() { val d = detail ?: return; val w = atWork ?: d.img; save("${d.short}.png", "image/png", Gltf.encodePng(w.rgba, w.w, w.h)) }
    override fun atImport() {
        val a = allTex ?: return; val d = detail ?: return
        host?.openDocument(arrayOf("image/*")) { u -> if (u != null) op("Membaca gambar…", "Gambar tidak bisa dibaca") {
            val name = displayName(u)
            val img = Images.decode(ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() })
            val t = d.tex
            fun commit(r: Rgba) = op("Menyandikan tekstur…", "Gagal") { afterAtCommit(d, a.commit(d, r, "impor $name (${r.w}×${r.h})")) }
            val resized = { Rgba(Images.resizeFiltered(img.rgba, img.w, img.h, t.width, t.height), t.width, t.height) }
            if (img.w == t.width && img.h == t.height) commit(img)
            else {
                val k = img.w.toDouble() / t.width
                if (Math.abs(img.h.toDouble() / t.height - k) < 0.01 && k >= 1 && k <= 8) onMain {
                    ui.confirm = Confirm("Tekstur HD?", "Gambar ${img.w}×${img.h} (${CharTex.fx(k, 2).removeSuffix(".00")}× tekstur ${t.width}×${t.height}).\n" +
                        "Simpan sebagai tekstur HD: hanya paket tekstur HD (Dolphin & SB3Utage, bukan Wii asli).", "Simpan sebagai HD", "Ubah ke ukuran asli",
                        onOk = { commit(img) }, onCancel = { commit(resized()) })
                } else commit(resized())
            }
        } }
    }
    override fun atRevert() {
        val a = allTex ?: return; val d = detail ?: return
        op { a.revert(d); checked = null; onMain { ui.atThumbs.remove(d.i) }; atSelectNow(d.i) }
    }
    override fun atCheckCopies() {
        val a = allTex ?: return; val d = detail ?: return
        op("Membandingkan salinan…") { val t = a.checkCopies(d); onMain { ui.atDetail = ui.atDetail?.let { x -> AllTexDetailUi(x.i, x.name, x.info, x.arc, x.dolphin, x.edited, t, false, x.image, x.w, x.h) } } }
    }
    override fun atBackToChars() { ui.atBack = false; ui.atDetail = null; go(Section.CHARS) }
    /** X14: the selected character texture in Semua Tekstur, with "← Karakter" */
    override fun texInAllTex() {
        val T = sel ?: return
        val name = T.ref.name; val arc = T.ref.path
        ui.atBack = true
        go(Section.ALLTEX)
        op("Mengindeks semua tekstur di disc…") {
            val a = allTex ?: return@op
            if (a.index == null) a.open(File(ctx.filesDir, "texindex").apply { mkdirs() }) { i, n -> progress("Mengindeks tabel ARC… $i/$n") }
            val (f, row) = a.find(name, arc)
            val cats = io.github.dezer04.sb3umodstudio.core.TexIndex.CATEGORIES.mapIndexedNotNull { k, c -> a.catCount[k]?.let { n -> k to "${c.second} (${AllTex.num(n)})" } }
            onMain { ui.atCats = cats; ui.atFolders = a.folders.toList(); ui.atTotal = a.index!!.count; ui.atCount = a.countText; ui.atFilter = f }
            filterNow(f)
            if (row != null) atSelectNow(row)
        }
    }

    // ---------------------------------------------------------------------------------------------- Mod
    private fun options() = ModOptions(ui.tested, ui.basesOnly, prefs.testedExtra, ui.texMode, ui.hdBoth, ui.hdMips, preview)
    private fun enterMod() { if (ui.step == 0 && preview == null) autoPreview() }
    private fun autoPreview() { val b = charShot ?: return; op { setPreview(Pictures.previewJpeg(b), "dari Karakter") } }
    private suspend fun setPreview(jpeg: ByteArray?, from: String) {
        preview = jpeg; checked = null
        val img = jpeg?.let { Pictures.decodeBitmap(it) }
        onMain {
            ui.preview = img?.asImageBitmap()
            ui.previewInfo = if (jpeg != null) "${ModPackage.PREVIEW_W}×${ModPackage.PREVIEW_H} JPG, ${CharTex.fx(jpeg.size / 1024.0, 0)} KB, $from. Ikut sebagai preview.jpg." else "Belum ada gambar."
        }
    }
    override fun setStep(i: Int) { ui.step = i; if (i == 0 && preview == null) autoPreview() }
    override fun next() {
        if (ui.step == 0) try { ModPackage.readMeta(ui.form, options()) } catch (e: IllegalArgumentException) { toast(e.message ?: "", err = true); return }
        ui.step = minOf(3, ui.step + 1)
    }
    override fun back() { ui.step = maxOf(0, ui.step - 1) }
    private var formJob: Job? = null
    override fun setForm(f: ModForm) { ui.form = f; formJob?.cancel(); formJob = viewModelScope.launch { delay(400); prefs.form = f } }
    override fun setTested(tag: String, on: Boolean) {
        val t = ui.tested.filter { it != tag } + if (on) listOf(tag) else emptyList()
        ui.tested = ui.baseTags.map { it.first }.filter { it in t } + t.filter { x -> ui.baseTags.none { it.first == x } }
        prefs.tested = ui.tested
    }
    override fun setBasesOnly(on: Boolean) { ui.basesOnly = on; prefs.basesOnly = on }
    override fun previewFromChar() {
        if (opened == null) { toast("Buka model dulu di bagian Karakter."); return }
        val b = charShot ?: run { toast("Buka model dulu di bagian Karakter."); return }
        op(errPrefix = "Gagal") { setPreview(Pictures.previewJpeg(b), "dari Karakter") }
    }
    override fun previewPick() {
        host?.openDocument(arrayOf("image/*")) { u -> if (u != null) op(errPrefix = "Gambar tidak bisa dibaca") {
            val bmp = Pictures.decodeBitmap(ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() })
            setPreview(Pictures.previewJpeg(bmp), displayName(u)); bmp.recycle()
        } }
    }
    override fun previewClear() { op { setPreview(null, "") } }
    override fun setTexMode(m: String) { ui.texMode = m }
    override fun setHdBoth(on: Boolean) { if (on && studio?.base == null) { toast("Pilih .patch terjemahan dulu (base, kanan atas)."); return }; ui.hdBoth = on }
    override fun setHdMips(on: Boolean) { ui.hdMips = on }

    private suspend fun makePackage(): Checked {
        val s = studio ?: throw IllegalArgumentException("Buka file game dulu.")
        val o = options(); val st = ModPackage.stamp(s, ui.form, o)
        checked?.let { if (it.stamp == st) return it }
        onMain { ui.modLog = "" }
        val c = ModPackage.make(s, ui.form, o, allTex?.index) { progress(it) }
        checked = c
        val w = c.hdWarn
        if (w != null) onMain { ui.hdWarn = w.map { ReportLine(it, 'w') }.ifEmpty { listOf(ReportLine("Nama tekstur HD cocok dengan base yang dipilih.", 'k')) } }
        return c
    }
    private fun log(t: String) = main.post { ui.modLog += t + "\n" }
    override fun check() {
        op("Membuat dan memeriksa paket…", onError = { e -> main.post { ui.checkReport = listOf(ReportLine(e.message ?: e.toString(), 'e')) }; toastErr(e) }) {
            val c = makePackage()
            val all = c.report(preview != null); val firstNote = all.size - c.notes.size
            val lines = all.mapIndexed { i, t -> ReportLine(t, if (i == 0) 'k' else if (i >= firstNote) 'w' else if (t.startsWith("+ salinan")) 'm' else ' ') }
            onMain { ui.checkReport = lines }
            toast("Paket lolos pemeriksaan.", action = "Ekspor") { ui.step = 3 }
        }
    }
    override fun exportPackage() {
        op("Membuat paket…", onError = { e -> log("Gagal: ${e.message}"); toastErr(e) }) {
            val c = makePackage()
            for (n in c.notes) log(n)
            @Suppress("UNCHECKED_CAST") log("Paket: ${(c.pkg.manifest["files"] as List<*>).size} file, ${CharTex.fx(c.pkg.bytes.size / 1024.0, 0)} KB.")
            for (cp in c.pkg.copies) log("  + salinan: $cp")
            log("Diperiksa: paket diterapkan ulang ke game-mu tanpa masalah.")
            save(ModPackage.fileName(c), "application/octet-stream", c.pkg.bytes)
        }
    }
    override fun exportRiivolution() {
        op("Membuat zip Riivolution…", onError = { e -> log("Gagal: ${e.message}"); toastErr(e) }) {
            val c = makePackage()
            val (zip, lines) = ModPackage.riivolution(studio!!, c) { progress(it) }
            lines.forEach { log(it) }
            save(ModPackage.riivolutionName(c), "application/zip", zip)
        }
    }
    override fun exportDolphin() {
        val s = studio ?: return
        if (s.hd.isEmpty()) { toast("Belum ada tekstur yang diubah."); return }
        op("Membuat paket tekstur Dolphin…") {
            val (zip, lines) = ModPackage.dolphinZip(s, ui.hdBoth, ui.hdMips) { progress(it) }
            lines.forEach { log(it) }
            save(ModPackage.DOLPHIN_ZIP, "application/zip", zip)
        }
    }
    override fun openPackage() { host?.openDocument(arrayOf("*/*")) { u -> if (u != null) openPackageUri(u) } }
    /** a .sb3umod from the picker or from "open with" / share */
    fun openPackageUri(u: Uri) {
        if (studio == null) { pendingPackage = u; toast("Buka file game dulu; paketnya dibuka sesudah itu."); return }
        op("Membuka paket…") { openPackageNow(u) }
    }
    private suspend fun openPackageNow(u: Uri) {
        val s = studio ?: return
        try {
            val bytes = ctx.contentResolver.openInputStream(u)!!.use { it.readBytes() }
            val p = ModPackage.open(s, bytes)
            checked = null
            prefs.form = p.form
            val tested = p.tested
            if (tested != null) { prefs.tested = tested; prefs.testedExtra = tested.filter { it != "jp" }; prefs.basesOnly = p.basesOnly == true }
            onMain { ui.form = p.form; if (tested != null) { ui.tested = tested; ui.basesOnly = p.basesOnly == true }; ui.section = Section.MOD }
            renderBaseTags()
            p.preview?.let { setPreview(it, "dari paket") }
            log("Paket ${p.name} dibuka: ${p.files} file.")
            toast("Paket ${p.name} dibuka: ${p.files} file.")
            opened?.let { m -> loadModel(ModelEntry(m.path, m.rmd), keepTab = true) }
        } catch (e: IllegalArgumentException) { toast("Paket tidak bisa dibuka: ${e.message}", err = true) }
    }

    // ---------------------------------------------------------------------------------------------- files out
    /** a file the user saves (CreateDocument); the toast names it */
    private fun save(name: String, mime: String, bytes: ByteArray) = main.post {
        val h = host ?: return@post
        h.createDocument(name, mime) { u ->
            if (u == null) return@createDocument
            op {
                ctx.contentResolver.openOutputStream(u, "wt")!!.use { it.write(bytes) }
                toast("$name disimpan.")
            }
        }
    }

    /** Back at the top: asks first when the mod holds edits (beforeunload) */
    fun confirmExit(exit: () -> Unit) {
        val s = studio
        if (s == null || !s.hasEdits) { exit(); return }
        ui.confirm = Confirm("Keluar dari Mod Studio?", "Perubahan yang belum diekspor akan hilang. Ekspor dulu di bagian Mod bila ingin menyimpannya.", "Keluar", "Batal", onOk = exit)
    }

    override fun onCleared() {
        studio?.game?.close()
        worker.close()
    }

    companion object {
        const val TAG = "SB3UMS"
        const val PAGE = 120
    }
}
