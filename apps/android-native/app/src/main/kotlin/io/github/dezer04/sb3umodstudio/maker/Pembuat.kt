// The Buat Karakter page at work (charwiz.js): a new character from one of the game's generals, in eight steps. What the
// character is made of is CharCore's; this keeps the character at work, shows it on the stage, keeps it in the app's folder
// after every change and makes the file. Files and models are worked on by the studio's thread. All methods are called on
// the main thread.
package io.github.dezer04.sb3umodstudio.maker

import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.dezer04.sb3umodstudio.Pictures
import io.github.dezer04.sb3umodstudio.core.Arc
import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.BaseInfo
import io.github.dezer04.sb3umodstudio.core.CharCore
import io.github.dezer04.sb3umodstudio.core.CharFx
import io.github.dezer04.sb3umodstudio.core.CharModel
import io.github.dezer04.sb3umodstudio.core.CharNote
import io.github.dezer04.sb3umodstudio.core.Draft
import io.github.dezer04.sb3umodstudio.core.DraftStore
import io.github.dezer04.sb3umodstudio.core.Expert
import io.github.dezer04.sb3umodstudio.core.FaceBox
import io.github.dezer04.sb3umodstudio.core.FxChoice
import io.github.dezer04.sb3umodstudio.core.FxPainter
import io.github.dezer04.sb3umodstudio.core.FxTone
import io.github.dezer04.sb3umodstudio.core.Game
import io.github.dezer04.sb3umodstudio.core.Gltf
import io.github.dezer04.sb3umodstudio.core.Lmt
import io.github.dezer04.sb3umodstudio.core.Motion
import io.github.dezer04.sb3umodstudio.core.MoveSet
import io.github.dezer04.sb3umodstudio.core.Moves
import io.github.dezer04.sb3umodstudio.core.OwnFile
import io.github.dezer04.sb3umodstudio.core.PartColour
import io.github.dezer04.sb3umodstudio.core.Rgba
import io.github.dezer04.sb3umodstudio.core.Rmd
import io.github.dezer04.sb3umodstudio.core.RmdModel
import io.github.dezer04.sb3umodstudio.core.Roster
import io.github.dezer04.sb3umodstudio.core.Tex
import io.github.dezer04.sb3umodstudio.core.VerifyRun
import io.github.dezer04.sb3umodstudio.core.Weapons
import io.github.dezer04.sb3umodstudio.fx.FxCanvas
import io.github.dezer04.sb3umodstudio.render.Images
import io.github.dezer04.sb3umodstudio.ui.MakerActions
import io.github.dezer04.sb3umodstudio.ui.MakerUi
import io.github.dezer04.sb3umodstudio.ui.ToneUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.util.Locale

class Pembuat(private val ui: MakerUi, private val scope: CoroutineScope, private val store: DraftStore, private val vm: Link,
              private val main: CoroutineDispatcher = Dispatchers.Main, private val disk: CoroutineDispatcher = Dispatchers.IO) : MakerActions {
    /** what the page needs from the studio around it */
    interface Link {
        val game: Game?
        /** the studio's thread */
        val worker: CoroutineDispatcher
        val stage: Stage
        /** the largest texture side of the 3D view */
        val maxView: Int
        /** "Pembuat" of the mod form */
        val author: String
        fun toast(text: String, err: Boolean = false)
        /** on the studio's thread, one operation after the other */
        fun op(busy: String, errPrefix: String = "", block: suspend () -> Unit): Job
        fun progress(text: String)
        fun ask(title: String, text: String, ok: String, onOk: () -> Unit)
        /** a file of the player's, read on the studio's thread */
        fun pick(mimes: Array<String>, busy: String, errPrefix: String, got: suspend (String, ByteArray) -> Unit)
        /** asks where to, writes, then says so */
        fun save(name: String, mime: String, bytes: ByteArray, done: () -> Unit)
        fun switched(on: Boolean)
    }
    /** the 3D view, as far as this page uses it */
    interface Stage {
        /** fit: the camera on the whole of it, a little further away than usual */
        fun show(m: RmdModel, tex: Map<String, Rgba>, idle: Motion?, fit: Boolean)
        fun paint(name: String, t: Rgba)
        fun hold(list: List<Pair<RmdModel, Int>>, tex: Map<String, Rgba>)
        fun putDown()
        fun move(m: Motion?, play: Boolean)
        fun back(f: Double)
        suspend fun photo(): Rgba?
    }

    companion object {
        val STEPS = listOf("base" to "Karakter asal", "name" to "Nama", "colour" to "Tampilan", "weapon" to "Senjata", "picture" to "Gambar", "strength" to "Kekuatan", "moves" to "Jurus", "check" to "Simpan")
        private val PARTS = mapOf("body" to "Baju", "coat" to "Jubah", "hair" to "Rambut")
        /** <general>_<costume>: where the game's own word doesn't fit what it is */
        private val PARTS_OF = mapOf("23_1" to mapOf("coat" to "Bawahan"))
        fun partName(d: Draft, p: String) = PARTS_OF["${d.base}_${d.costume}"]?.get(p) ?: PARTS[p] ?: "Bagian lain"
        /** what the boxes show before anything is chosen */
        val PART = ToneUi(false, 210.0, 1.2, 2.0); val WEAPON = ToneUi(false, 0.0, 1.2, 1.4); val EFFECTS = ToneUi(false, 0.0, 1.4, 1.0)
        private const val TAG = "aaaaaa"
        private val ID: NumberFormat = NumberFormat.getIntegerInstance(Locale("id", "ID"))
        fun number(n: Number): String = synchronized(ID) { ID.format(n) }
    }

    // ---------------------------------------------------------------------------------------------- the newest request after the one at work
    /** sliders ask far more often than the work can be done: one run at a time, and always one after the last request */
    private inner class Latest(private val wait: Long, private val work: suspend () -> Unit) {
        private var again = false; private var job: Job? = null
        fun ask() {
            again = true
            if (job?.isActive == true) return
            job = scope.launch { while (again) { if (wait > 0) delay(wait); again = false; try { work() } catch (e: CancellationException) { throw e } catch (e: Throwable) { Log.w("Pembuat", "latest", e) } } }
        }
        suspend fun settle() { job?.join() }
    }

    // ---------------------------------------------------------------------------------------------- the character at work
    private val d: Draft? get() = ui.d
    /** everything read from the disc for the general it is made from */
    private class General(val game: Game, val base: Int, val info: BaseInfo, val model: ByteArray, val idle: Motion?)
    private var g: General? = null
    private var own = CharCore.Own()
    private var body: RmdModel? = null
    private var looks: List<Pair<String, List<String>>> = emptyList(); private var pics: Map<String, Rgba> = emptyMap()
    private var turn = 0; private var wide = false; private var playing: Any? = null; private var told = false

    private val saver = Latest(500) { keep() }
    private val writing = Mutex()                                   // the newest state is written last
    private suspend fun keep(): Unit = writing.withLock {
        val x = d ?: return@withLock
        try { withContext(disk) { store.save(x.copy(saved = System.currentTimeMillis())) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.w("Pembuat", "keep", e); if (!told) { told = true; vm.toast("Pekerjaanmu tidak bisa disimpan di HP ini. Simpan karaktermu sebelum menutup aplikasi.", err = true) } }
    }
    /** something changed: shown now, kept a moment later; a finished file is no longer this character's */
    private fun set(f: (Draft) -> Draft) { ui.d = f(d ?: return); ui.saved = null; sums(); saver.ask() }

    // ---------------------------------------------------------------------------------------------- coming and going
    fun enter() {
        if (d != null) again() else home()
        if (ui.faces.isEmpty()) faces()
    }
    fun leave() { stand(); if (d != null) scope.launch { keep() } }
    /** another game: the characters stay, what was read for them does not */
    fun reset() { turn++; g = null; own = CharCore.Own(); body = null; pics = emptyMap(); looks = emptyList(); atlas = null; ui.faces = emptyMap(); ui.fxPics = emptyMap(); effects.clear(); battle = null }
    /** the app is closed: what is not on the disk yet goes there without the page */
    fun finish() { val x = d ?: return; Thread { try { store.save(x.copy(saved = System.currentTimeMillis())) } catch (e: Exception) { Log.w("Pembuat", "finish", e) } }.start() }
    override fun show(on: Boolean) { ui.shown = on; vm.switched(on) }

    override fun home() {
        scope.launch {
            keep(); stand(); turn++
            ui.d = null; ui.saved = null
            // one this version can't read (made by a newer app) is not shown, and not lost
            ui.list = withContext(disk) { store.list().filter { !it.broken } }
        }
    }
    override fun create() {
        val x = Draft(store.newKey(), author = vm.author.trim())
        start(x); saver.ask()
    }
    override fun open(key: String) {
        vm.op("Membuka karakter…") {
            var x = withContext(disk) { store.load(key) } ?: throw IllegalArgumentException("Karakter ini tidak bisa dibuka.")
            val gone = listOfNotNull(x.model, x.weapon.own).filter { it.glb == null }
            if (x.model?.glb == null) x = x.copy(model = null)
            if (x.weapon.own?.glb == null) x = x.copy(weapon = x.weapon.copy(own = null))
            for (f in gone) vm.toast("File ${f.file} tidak ada lagi di HP ini. Pilih lagi filenya.")
            withContext(main) { start(x) }
        }
    }
    private fun start(x: Draft) {
        ui.d = x.copy(step = if (STEPS.any { it.first == x.step }) x.step else "base")
        ui.saved = null; ui.wantModel = false; ui.wantWeapon = false; ui.notes = emptyList(); ui.modelInfo = ""; ui.weaponInfo = ""; ui.grid = null; ui.big = null; ui.bust = null; ui.fxPics = emptyMap()
        g = null; own = CharCore.Own(); told = false
        sums(); again()
    }
    /** the stage was somebody else's, or the general is another one: all of it read and shown again */
    private fun again() { vm.op("Membuka karakter…") { general() } }
    override fun delete(e: DraftStore.Entry) {
        vm.ask("Hapus \"${e.name.ifEmpty { "karakter ini" }}\"?", "Tidak bisa dikembalikan.", "Hapus") {
            scope.launch { ui.list = withContext(disk) { store.delete(e.key); store.list().filter { !it.broken } } }
        }
    }

    // ---------------------------------------------------------------------------------------------- the general: values, model, pictures (studio's thread)
    private suspend fun <T> onMain(f: suspend () -> T): T = withContext(main) { f() }
    private fun decode(b: ByteArray, @Suppress("UNUSED_PARAMETER") mime: String) = MakerArt.inside(b)
    private val resize = Images::resizeFiltered
    private fun small(p: Rgba): Rgba { var r = p.rgba; var w = p.w; var h = p.h; while (maxOf(w, h) > vm.maxView) { r = Tex.downsample(r, w, h); w = maxOf(1, w shr 1); h = maxOf(1, h shr 1) }; return Rgba(r, w, h) }
    private fun pictures(a: Arc): Map<String, Rgba> = a.members.filter { it.type == ArcTypes.TEX }.associate { it.short to Tex.rgba(it.data).let { p -> Rgba(p.rgba, p.w, p.h) } }

    private suspend fun general() {
        val game = vm.game ?: return; val x = onMain { d } ?: return; val pl = Roster.BASES[x.base].pl
        val now = onMain { g }
        if (now == null || now.game !== game || now.base != x.base) {
            val info = CharCore.readBase(game, x.base); val model = game.read("nativeWii/" + CharCore.modelPath(x)) ?: throw IllegalArgumentException("Model karakter asal tidak ditemukan.")
            val lmt = game.read("nativeWii/rom/player/$pl/${pl}_def.arc")?.let { Arc.parse(it).get("motion\\$pl\\$pl", ArcTypes.LMT) }
            val idle = lmt?.let { m -> Lmt.listMotions(m.data).firstOrNull { it.index == 0 }?.let { Lmt.readMotion(m.data, it) } }
            val mine = CharCore.readOwn(game, x, ::decode)
            val others = Roster.BASES.filter { it.id != x.base && game.has("nativeWii/" + CharFx.effectFile(it.id)) }.map { it.id to it.name }
            val same = onMain {
                if (d?.key != x.key || d?.base != x.base) false              // another one was chosen meanwhile: nothing of two generals may mix
                else { g = General(game, x.base, info, model, idle); own = mine; ui.info = info; ui.notes = mine.notes; ui.fxOthers = others; true }
            }
            if (!same) return
        }
        model(fit = true)
        onMain { d?.let { stepIn(it.step) } }
    }
    private fun stopped(of: String) = own.notes.any { it.of == of && it.level == "stop" }
    private fun unfit(of: String, e: Exception) { own = CharCore.Own(own.model, own.weapon, own.notes + CharNote("stop", "UNFIT", e.message ?: e.toString(), of)); ui.notes = own.notes }

    /** the character on the stage: the general's body, or the own model exactly as it goes into the file */
    private suspend fun model(fit: Boolean = false) {
        val x = onMain { d } ?: return; val from = onMain { g } ?: return; val mine = onMain { own }; val stop = onMain { stopped("model") }; val my = onMain { ++turn }
        val arc = Arc.parse(from.model); val game = pictures(arc)
        val parts = CharCore.colourParts(arc, x.base).filter { it.key != "face" }.map { (p, names) -> p to names.map { it.substringAfterLast('\\') } }
        var put: CharModel.Put? = null; val file = x.model; val made = mine.model
        if (made != null && file != null && !stop) try { put = CharModel.putModel(arc, CharCore.modelMember(x), made, CharModel.Options(file.add, file.bright, TAG, resize)) }
            catch (e: IllegalArgumentException) { onMain { unfit("model", e) } }
        val shown = try { Rmd.parse(arc.get(CharCore.modelMember(x), ArcTypes.RMD)!!.data) } catch (e: Exception) { Log.w("Pembuat", "model", e); null }
        val tex = LinkedHashMap(pictures(arc))
        for ((p, names) in parts) { val c = x.colours[p]?.takeIf { it.on } ?: continue; for (n in names) game[n]?.let { tex[n] = Rgba(CharCore.paintPart(it.rgba, it.w, it.h, c), it.w, it.h) } }
        val view = tex.mapValues { small(it.value) }
        onMain {
            if (my != turn || d?.key != x.key) return@onMain                // something newer is on its way
            looks = parts; pics = game; body = shown; ui.parts = parts.map { it.first to partName(x, it.first) }
            ui.modelInfo = put?.let { "${number(it.triangles)} segitiga di game" } ?: ""
            // the general's colours are only there while something of the general is
            ui.ownColours = file?.add == false && put?.usesGame != true
            if (shown == null) { ui.stage = "Model tidak bisa ditampilkan."; return@onMain }
            ui.stage = null; vm.stage.show(shown, view, from.idle, fit); if (fit) wide = false
            if (d?.step == "weapon") { frame(true); arms.ask() }
        }
    }
    /** the camera: what is held in front of the body needs room */
    private fun frame(weapon: Boolean) { if (weapon != wide) { vm.stage.back(if (weapon) 1.3 else 1 / 1.3); wide = weapon } }

    private val wet = LinkedHashSet<String>()
    /** the chosen colours on the model; also before a photo is taken of it */
    private val painter = Latest(30) {
        while (wet.isNotEmpty()) {
            val p = wet.first(); wet.remove(p); val c = d?.colours?.get(p); val names = looks.firstOrNull { it.first == p }?.second ?: continue; val from = pics; val my = turn
            val out = withContext(vm.worker) { names.mapNotNull { n -> from[n]?.let { n to small(if (c?.on == true) Rgba(CharCore.paintPart(it.rgba, it.w, it.h, c), it.w, it.h) else it) } } }
            if (my == turn) for ((n, t) in out) vm.stage.paint(n, t)
        }
    }
    /** the first weapon in the character's hands */
    private val arms = Latest(60) {
        val x = d; val from = g; val on = body
        if (x != null && from != null && on != null && x.step == "weapon") {
            val my = turn; val mine = own.weapon.takeIf { !stopped("weapon") }
            try {
                val hand = withContext(vm.worker) {
                    from.game.read("nativeWii/" + CharCore.weaponPath(x, 0))?.let { bytes ->
                        val arc = Arc.parse(bytes); val put = CharCore.dressWeapon(arc, x, mine, TAG, resize)
                        val models = arc.members.filter { it.type == ArcTypes.RMD }.map { Weapons.WeaponModel(it.short, Rmd.parse(it.data), it.name) }
                        val plan = Weapons.weaponPlan(on, models).first; val stiff = plan.filter { it.m.model.wrapper.joints == 0 }
                        // 22's shuriken only come with joints of their own: better at rest than not there
                        Triple((stiff.ifEmpty { plan }).map { it.m.model to it.attach }, pictures(arc).mapValues { small(it.value) }, put)
                    }
                }
                if (my == turn && d?.step == "weapon" && hand != null) { vm.stage.hold(hand.first, hand.second); ui.weaponInfo = hand.third?.let { "${number(Math.round(it.triangles))} segitiga di game" } ?: "" }
            } catch (e: IllegalArgumentException) { if (my == turn) { unfit("weapon", e); sums() } }
        }
    }

    // ---------------------------------------------------------------------------------------------- steps
    private fun sums() {
        val x = d ?: return; val stops = CharCore.checkDraft(x, ui.info?.takeIf { it.base == x.base }, own.notes).count { it.level == "stop" }; val n = x.colours.values.count { it.on }
        val changed = listOfNotNull("jurus".takeIf { x.moves != null && !Moves.samePlain(x.moves, x.base) }, "efek".takeIf { CharFx.any(x.fx) })
        val s = x.strength; val file = x.model
        ui.sums = mapOf("base" to Roster.BASES[x.base].name, "name" to x.name.ifEmpty { "belum diisi" },
            "colour" to if (file != null) (if (file.add) "badan + modelku" else "model sendiri") else if (n > 0) "$n bagian" else "belum diubah",
            "weapon" to if (x.weapon.own != null) "senjata sendiri" else if (x.weapon.colour?.on == true) "diwarnai" else "asli",
            "picture" to if (x.cg != null) "sudah ada" else "belum ada", "moves" to if (changed.isNotEmpty()) changed.joinToString(" dan ") + " diubah" else "asli",
            "strength" to if (x.expert != null) "angka sendiri" else if (listOf(s.health, s.attack, s.defense).all { it == "normal" }) "sama" else "diubah",
            "check" to if (stops > 0) "$stops belum lengkap" else "siap")
    }
    override fun step(name: String) {
        val x = d ?: return
        if (x.step != name) set { it.copy(step = name) }
        stepIn(name)
    }
    private fun stepIn(name: String) {
        if (name != "moves") stand()
        if (name != "weapon") vm.stage.putDown()
        frame(name == "weapon")
        when (name) { "weapon" -> arms.ask(); "picture" -> pictured.ask(); "strength" -> numbers(); "moves" -> effects.ask(); "check" -> check() }
    }
    override fun next(by: Int) { val x = d ?: return; val at = STEPS.indexOfFirst { it.first == x.step } + by; if (at in STEPS.indices) step(STEPS[at].first) }
    override fun edit(f: (Draft) -> Draft) = set(f)

    // 1 Karakter asal
    private var atlas: Rgba? = null
    private fun faces() {
        val game = vm.game ?: return
        scope.launch {
            val a = withContext(vm.worker) { try { atlas(game) } catch (e: Exception) { Log.w("Pembuat", "atlas", e); null } } ?: return@launch
            ui.faces = withContext(vm.worker) { CharCore.FIRST_BASES.associateWith { b -> val (u, v) = Roster.faceUV(b); image(Roster.blit(Roster.blank(72, 72), a, u, v, 72, 72, 0, 0)) } }
        }
    }
    private fun atlas(game: Game): Rgba? = atlas ?: (if (game.has(Roster.ATLAS_PATH)) game.read(Roster.ATLAS_PATH)?.let { Roster.picture(it, Roster.ATLAS_MEMBER) } else null).also { atlas = it }
    private fun image(p: Rgba): ImageBitmap = Pictures.image(p.rgba, p.w, p.h)
    override fun setBase(base: Int) {
        val x = d ?: return; if (x.base == base) return
        set {
            val y = it.copy(base = base, colours = emptyMap(), moves = null, fx = null, ally = if (it.ally == base) -1 else it.ally)
            if (y.photo && y.model?.add != false) y.copy(cg = null, face = null, photo = false) else y       // it shows the general before
        }
        again()
    }

    // 3 Tampilan, 4 Senjata
    override fun setColour(part: String, t: ToneUi) { set { it.copy(colours = it.colours + (part to PartColour(t.on, t.hue, t.sat, t.light))) }; wet.add(part); painter.ask() }
    override fun setWeaponColour(t: ToneUi) { set { it.copy(weapon = it.weapon.copy(colour = PartColour(t.on, t.hue, t.sat, t.light, keepSkin = false))) }; arms.ask() }
    /** a file, or how it is used, has changed: read what is new, build, show */
    private fun remake(read: Boolean) { vm.op("Menyiapkan model…") { redo(read) } }
    private suspend fun redo(read: Boolean) {
        val game = vm.game ?: return
        if (read) { val x = onMain { d } ?: return; val mine = CharCore.readOwn(game, x, ::decode); onMain { if (d?.model === x.model && d?.weapon?.own === x.weapon.own) { own = mine; ui.notes = mine.notes } } }
        model(); onMain { sums() }
    }
    override fun shape(weapon: Boolean, own: Boolean) {
        val x = d ?: return; val has = if (weapon) x.weapon.own != null else x.model != null
        if (own) { if (weapon) ui.wantWeapon = true else ui.wantModel = true; return }
        if (!has) { if (weapon) ui.wantWeapon = false else ui.wantModel = false; return }
        vm.ask(if (weapon) "Hapus senjatamu dari karakter ini?" else "Hapus modelmu dari karakter ini?", (if (weapon) x.weapon.own else x.model)!!.file, "Hapus") { drop(weapon, want = false) }
    }
    override fun dropFile(weapon: Boolean) = drop(weapon, want = true)
    private fun drop(weapon: Boolean, want: Boolean) {
        if (weapon) { ui.wantWeapon = want; set { it.copy(weapon = it.weapon.copy(own = null)) } } else { ui.wantModel = want; set { it.copy(model = null) } }
        remake(true)
    }
    override fun pickFile(weapon: Boolean) = vm.pick(arrayOf("*/*"), "Menyiapkan model…", "File tidak bisa dibuka") { name, bytes ->
        onMain { val f = OwnFile(name, bytes); if (weapon) { set { it.copy(weapon = it.weapon.copy(own = f)) }; ui.wantWeapon = false } else { set { it.copy(model = f) }; ui.wantModel = false } }
        redo(true)
    }
    override fun addToBody(on: Boolean) { set { it.copy(model = it.model?.with(add = on)) }; remake(true) }
    override fun bright(weapon: Boolean, on: Boolean) {
        if (weapon) { set { it.copy(weapon = it.weapon.copy(own = it.weapon.own?.with(bright = on))) }; arms.ask() } else { set { it.copy(model = it.model?.with(bright = on)) }; remake(false) }
    }
    override fun sheath(on: Boolean) { set { it.copy(weapon = it.weapon.copy(sheath = on)) }; arms.ask() }
    /** the general's body or first weapon for Blender, from the player's own disc */
    override fun original(weapon: Boolean) {
        val x = d ?: return; val game = vm.game ?: return; val latin = Roster.BASES[x.base].name.lowercase().replace(Regex("[^a-z]+"), "-")
        vm.op("Menyiapkan file…") {
            val arc = Arc.parse(game.read("nativeWii/" + if (weapon) CharCore.weaponPath(x, 0) else CharCore.modelPath(x)) ?: throw IllegalArgumentException("Model karakter asal tidak ditemukan."))
            val m = (if (weapon) arc.members.firstOrNull { it.type == ArcTypes.RMD } else arc.get(CharCore.modelMember(x), ArcTypes.RMD)) ?: throw IllegalArgumentException("Model karakter asal tidak ditemukan.")
            val glb = Gltf.exportGlb(Rmd.parse(m.data), m.short, pictures(arc).mapValues { Gltf.ExportTex(it.value.rgba, it.value.w, it.value.h) })
            vm.save(if (weapon) "$latin-senjata.glb" else "$latin.glb", "model/gltf-binary", glb) {}
        }
    }

    // 5 Gambar
    private val pictured = Latest(40) {
        val x = d; val game = vm.game
        if (x != null) {
            val (a, b, c) = withContext(vm.worker) {
                val p = CharCore.makePictures(x, MakerArt::text)
                Triple(image(Roster.gridPreview(p["face"], game?.let { atlas(it) })), image(Roster.portraitPreview(p["cg"], p["name"])), image(p["cp_face"] ?: MakerArt.empty()))
            }
            if (d?.key == x.key) { ui.grid = a; ui.big = b; ui.bust = c }
        }
    }
    override fun pickPicture() = vm.pick(arrayOf("image/*"), "Membaca gambar…", "Gambar tidak bisa dibuka") { _, bytes ->
        val p = MakerArt.big(bytes); onMain { set { it.copy(cg = p, face = null, photo = false) }; pictured.ask() }
    }
    override fun pickCrest() = vm.pick(arrayOf("image/*"), "Membaca gambar…", "Gambar tidak bisa dibuka") { _, bytes ->
        val p = MakerArt.crest(bytes); onMain { set { it.copy(kamon = p) }; pictured.ask() }
    }
    override fun dropCrest() { set { it.copy(kamon = null) }; pictured.ask() }
    override fun setFace(b: FaceBox) { set { it.copy(faceBox = b) }; pictured.ask() }
    /** the model as it stands on the page, without the ground, cut to its edges */
    override fun photo() {
        vm.op("Menyiapkan gambar…") {
            onMain { painter.settle() }
            val (p, box) = vm.stage.photo()?.let { MakerArt.photo(it) } ?: throw IllegalArgumentException("Model belum tampil.")
            onMain { set { it.copy(cg = p, face = null, photo = true, faceBox = box) }; pictured.ask() }
        }
    }

    // 6 Kekuatan
    private fun numbers() {
        val x = d ?: return; val i = ui.info?.takeIf { it.base == x.base } ?: return; val s = CharCore.strengthOf(i, x.copy(expert = null)).stats
        ui.now = mapOf("health" to ((s?.get("hp") as? Number)?.toInt() ?: i.hp.toInt()), "defense" to ((s?.get("defense") as? Number)?.toInt() ?: i.defense.toInt()))
    }
    override fun strength(what: String, v: String) {
        set { val s = it.strength; it.copy(expert = null, strength = when (what) { "health" -> s.copy(health = v); "attack" -> s.copy(attack = v); else -> s.copy(defense = v) }) }
        numbers()
    }
    override fun expert(e: Expert) = set { it.copy(expert = e.takeIf { v -> v.hp != null || v.attack != null || v.defense != null }) }

    // 7 Jurus: skills
    /** the character stands still again */
    private fun stand() { if (playing == null) return; playing = null; vm.stage.move(g?.idle, false) }
    /** one skill, again and again, on the stage: the first motion of its file that is more than a step into it */
    private fun play(skill: String) {
        val x = d ?: return; val game = vm.game ?: return; val pl = Roster.BASES[x.base].pl; val my = Any(); playing = my
        scope.launch {
            val m = withContext(vm.worker) {
                try {
                    val lmt = game.read("nativeWii/rom/player/$pl/${pl}_$skill.arc")?.let { Arc.parse(it).get("motion\\$pl\\${pl}_$skill", ArcTypes.LMT) }
                    lmt?.let { l -> val all = Lmt.listMotions(l.data); (all.firstOrNull { it.frames >= 60 } ?: all.firstOrNull())?.let { Lmt.readMotion(l.data, it) } }
                } catch (e: Exception) { Log.w("Pembuat", "play", e); null }
            }
            if (m != null && playing === my && d?.key == x.key) vm.stage.move(m, true)
        }
    }
    override fun setMoves(m: MoveSet?, show: String?) {
        set { it.copy(moves = m?.takeIf { n -> !Moves.samePlain(n, it.base) }) }
        if (m == null) stand() else if (!show.isNullOrEmpty()) play(show)
    }

    // 7 Jurus: effects
    private fun setFx(f: FxChoice) { set { it.copy(fx = f.takeIf { v -> CharFx.any(v) || v.groups.isNotEmpty() || v.all != null }) }; effects.ask() }
    private fun ToneUi.tone(on: Boolean = this.on) = FxTone(on, hue, sat, light, true)
    override fun fxAll(t: ToneUi) { val x = d ?: return; setFx(CharFx.read(x.fx).copy(all = t.tone())) }
    override fun fxTone(group: String, t: ToneUi) { val x = d ?: return; val f = CharFx.read(x.fx); setFx(f.copy(groups = f.groups + (group to t.tone(true)))) }
    override fun fxGroup(group: String, choice: String) {
        val x = d ?: return; val f = CharFx.read(x.fx); val game = vm.game ?: return; val other = choice.toIntOrNull()
        if (other == null) {
            val was = f.groups[group] ?: FxTone(false, 210.0, 1.4, 1.0, true)
            setFx(f.copy(from = f.from - group, groups = if (choice == "all") f.groups - group else f.groups + (group to was.copy(on = choice == "own", white = true))))
            return
        }
        // does it fit into this character? Tried before it is taken
        vm.op("Menyiapkan efek…") {
            val n = f.copy(groups = f.groups - group, from = f.from + (group to other))
            val bad = try {
                fun put(from: Map<String, Int>) = CharFx.dress(game, x.base, Arc.parse(game.read("nativeWii/" + CharFx.effectFile(x.base))!!), FxChoice(from = from))
                if (put(mapOf(group to other)).isEmpty()) "${Roster.BASES[other].name} tidak punya efek untuk bagian ini." else { if (n.from.size > 1) put(n.from); null }
            } catch (e: IllegalArgumentException) { e.message ?: e.toString() }
            onMain { if (d?.key == x.key && d?.base == x.base) { if (bad != null) vm.toast(bad, err = true) else setFx(n) } }
        }
    }
    /** what stands for a kind of attack: of its most used effects the one with the most to see */
    private class Look(val data: ByteArray, val painter: FxPainter)
    private inner class Effects(private val pages: Latest) {
        private val looks = HashMap<String, Look?>(); private val painters = object : LinkedHashMap<Int, Pair<Arc, FxPainter>>(8, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, Pair<Arc, FxPainter>>) = size > 4 }
        fun ask() = pages.ask()
        @Synchronized fun clear() { looks.clear(); painters.clear() }
        @Synchronized fun of(game: Game, base: Int, group: String): Look? = looks.getOrPut("$base.$group") {
            val (def, p) = painters.getOrPut(base) { val a = Arc.parse(game.read("nativeWii/" + CharFx.effectFile(base))!!); a to FxPainter(listOfNotNull(a, shared(game))) }
            var best: ByteArray? = null; var most = 0
            for (e in CharFx.effectsOf(game, base).list.filter { it.group == group }.sortedByDescending { it.uses[group] ?: 0 }.take(6)) {
                val data = def.get(e.path, ArcTypes.EFL)?.data ?: continue; val n = p.pieces(data, 40, 30).size; if (n > most) { most = n; best = data }
            }
            best?.let { Look(it, p) }
        }
    }
    private var battle: Arc? = null
    private fun shared(game: Game): Arc? = battle ?: game.read("nativeWii/rom/battle.arc")?.let { Arc.parse(it) }?.also { battle = it }
    /** the four small pictures: each kind of attack as it is chosen */
    private val effects: Effects = Effects(Latest(80) { drawEffects() })
    private suspend fun drawEffects() {
        for (group in CharFx.GROUPS) {
            val x = d ?: return; val game = vm.game ?: return; if (x.step != "moves") return
            val f = CharFx.read(x.fx); val key = listOf(f.from[group] ?: x.base, CharFx.colour(f, group))
            if (drawn[group] == key && group in ui.fxPics) continue
            val pic = withContext(vm.worker) {
                try { effects.of(game, f.from[group] ?: x.base, group)?.let { l -> FxCanvas.paint(l.painter.pieces(CharFx.paint(l.data, CharFx.colour(f, group)), 200, 150), 200, 150, bright = true).asImageBitmap() } }
                catch (e: Exception) { Log.w("Pembuat", "effect", e); null }
            }
            if (d?.key != x.key || d?.base != x.base) return
            drawn[group] = key; ui.fxPics = if (pic != null) ui.fxPics + (group to pic) else ui.fxPics - group
        }
    }
    private val drawn = HashMap<String, Any?>()

    // 8 Periksa & simpan
    private fun check() { val x = d ?: return; ui.check = CharCore.checkDraft(x, ui.info?.takeIf { it.base == x.base }, own.notes) }
    override fun shorten() { set { CharCore.shortIds(it) }; check(); vm.toast("Kode baru: ${d?.modId}") }
    override fun save() {
        val game = vm.game ?: return; if (d == null) return
        vm.op("Membuat karakter…") {
            val x = onMain { set { CharCore.giveIds(it) }; d!! }
            val r = CharCore.build(game, x, MakerArt::text, ::decode, resize) { vm.progress("Menyiapkan $it…") }
            vm.progress("Memeriksa karakter…")
            // the verdict, not the answer's level: a file that can't be installed is only 'risk' there
            val v = VerifyRun.run(r.bytes, game)
            if (v.verdict == "crash") { val a = v.answer; throw IllegalArgumentException("${a.title}. ${a.text}") }
            val name = "${x.modId}-${x.version}.sb3umod"; val kb = maxOf(1, Math.round(r.bytes.size / 1024.0).toInt())
            onMain { keep() }
            vm.save(name, "application/octet-stream", r.bytes) { if (d?.modId == x.modId) ui.saved = name to kb }
        }
    }
}
