// The Efek panel at work (effects.js): reads the effects of a character, draws their pictures as the colour controls change,
// and puts what is chosen into the mod. Files and pictures are worked on by the studio's thread, a picture at a time, so an
// operation never waits for a whole list. All methods are called on the main thread.
package io.github.dezer04.sb3umodstudio.fx

import android.util.Log
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.graphics.asImageBitmap
import io.github.dezer04.sb3umodstudio.core.Fx
import io.github.dezer04.sb3umodstudio.core.FxEdit
import io.github.dezer04.sb3umodstudio.core.FxPainter
import io.github.dezer04.sb3umodstudio.core.Arc
import io.github.dezer04.sb3umodstudio.core.studio.Chars
import io.github.dezer04.sb3umodstudio.core.studio.Effects
import io.github.dezer04.sb3umodstudio.core.studio.FxChar
import io.github.dezer04.sb3umodstudio.core.studio.FxEntry
import io.github.dezer04.sb3umodstudio.core.studio.FxForm
import io.github.dezer04.sb3umodstudio.core.studio.Studio
import io.github.dezer04.sb3umodstudio.ui.FxActions
import io.github.dezer04.sb3umodstudio.ui.FxCardUi
import io.github.dezer04.sb3umodstudio.ui.FxLayerUi
import io.github.dezer04.sb3umodstudio.ui.FxOpenUi
import io.github.dezer04.sb3umodstudio.ui.FxPic
import io.github.dezer04.sb3umodstudio.ui.FxSwapUi
import io.github.dezer04.sb3umodstudio.ui.FxUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class Efek(private val ui: FxUi, private val scope: CoroutineScope, private val vm: Link, private val main: CoroutineDispatcher = Dispatchers.Main) : FxActions {
    /** what the panel needs from the studio around it */
    interface Link {
        val studio: Studio?
        val char: String?
        /** the studio's thread */
        val worker: CoroutineDispatcher
        fun toast(text: String, err: Boolean = false)
        /** on the studio's thread, one operation after the other; the change list is drawn again after it */
        fun op(busy: String, errPrefix: String, block: suspend () -> Unit): Job
        fun edited(what: String)
        fun texture(name: String, arc: String)
        /** the panel wants the whole height: the 3D view shows no effects */
        fun roomy(on: Boolean)
    }

    /** everything that belongs to one opened game */
    private class Work(val s: Studio) {
        val fx = Effects(s)
        @Volatile var own = FxPainter(); @Volatile var other = FxPainter()
        /** the textures and pieces it keeps are for a panel that is open */
        fun rest() { own = FxPainter(); other = FxPainter() }
        private var battle: Arc? = null
        fun battle(): Arc = s.edits[Effects.BATTLE] ?: battle ?: s.getArc(Effects.BATTLE).also { battle = it }
    }
    private var w: Work? = null
    private fun work(): Work? { val s = vm.studio ?: return null; return w?.takeIf { it.s === s } ?: Work(s).also { w = it } }

    private var shown = false
    private var C: FxChar? = null; private var stamp = -1        // what is on the screen, and the state of the edits it was read from
    private var sel: FxEntry? = null
    private var from: FxChar? = null; private var src: FxEntry? = null
    private var vmChar: String? = null                            // the character the Karakter tab had when this panel took it over
    private var loadRun: Job? = null

    // ---------------------------------------------------------------------------------------------- coming and going
    fun enter() {
        shown = true; vm.roomy(true)
        val c = vm.char
        if (c != null && c != vmChar) { vmChar = c; if (ui.pl != c) choose(c) }
        load()
    }
    /** another tab, another view: no pictures are drawn behind it */
    fun leave() { shown = false }
    fun hidden() { leave(); w?.rest(); vm.roomy(false) }
    /** another game was opened */
    fun reset() {
        loadRun?.cancel(); w = null; vmChar = null; choose(null); ui.chars = emptyList(); ui.empty = ""
    }
    /** the edits changed from elsewhere (undo, a restored file, an opened package) */
    fun refresh(paths: Set<String>) { val pl = ui.pl ?: return; if (shown && Effects.paths(pl).any { it in paths }) load() }

    private fun choose(pl: String?) {
        ui.pl = pl; C = null; stamp = -1; ui.cards = null; ui.pics.clear(); drawn.clear(); ui.form = FxForm(); ui.list = LazyGridState()
        shut()
    }
    override fun setChar(pl: String) { if (pl != ui.pl) { choose(pl); load() } }

    private fun load() {
        val w = work() ?: return; val pl = ui.pl
        if (ui.chars.isEmpty()) ui.chars = Chars.list(w.s).filter { w.fx.has(it.pl) }.map { it.pl to "${it.pl.drop(2)} · ${it.name}" }
        if (pl == null) { ui.cards = emptyList(); ui.empty = "Pilih karakter dulu, nanti semua efeknya tampil di sini."; return }
        if (C?.pl == pl && stamp == w.s.history.version) { draw(); return }
        loadRun?.cancel()
        loadRun = vm.op("Membaca efek…", "Efek tidak bisa dibaca") {
            try {
                val v = w.s.history.version; val c = w.fx.read(pl)
                val cards = c.list.map { FxCardUi(it.slot, it.name, w.fx.usesText(it, pl), it.changed, it.off) }
                val keep = c.list.firstOrNull { it.path == sel?.path }; val open = keep?.let { openUi(w, c, it) }
                withContext(main) { if (ui.pl == pl && this@Efek.w === w) show(c, v, cards, keep, open) }
            } catch (e: CancellationException) { throw e }
            catch (e: Throwable) { withContext(main) { if (ui.pl == pl && C == null) { ui.cards = emptyList(); ui.empty = "Efek karakter ini tidak bisa dibaca." } }; throw e }
        }
    }
    private fun show(c: FxChar, v: Int, cards: List<FxCardUi>, keep: FxEntry?, open: FxOpenUi?) {
        // a texture may have changed and the effect not: every picture is made again, the old one stays until then
        if (c !== C) { drawn.clear(); bigOf = null }
        C = c; stamp = v; ui.cards = cards; ui.empty = ""
        ui.count = "${c.list.size} efek" + if (c.changed > 0) " · ${c.changed} diubah" else ""
        if (sel != null) { sel = keep; ui.open = open; if (open == null) shut() else if (ui.group != 0L && open.groups.none { it.first == ui.group }) ui.group = 0 }
        draw()
    }

    // ---------------------------------------------------------------------------------------------- one effect
    private fun groups(d: ByteArray, one: String) = FxEdit.groupBits(d).let { g -> if (g.size < 2) emptyList() else g.map { (1L shl it) to "$one ${it + 1}" } }
    private fun openUi(w: Work, c: FxChar, e: FxEntry): FxOpenUi {
        val layers = FxPainter.layersOf(e.data).mapIndexed { i, l -> FxLayerUi(i, FxEdit.kindName(l.type), "${(l.tex ?: l.model)?.let(Studio::short) ?: ""} ×${l.els.size}".trim() + if (l.sub) " · menggelapkan" else "",
            (l.rgba[0] shl 16) or (l.rgba[1] shl 8) or l.rgba[2], !l.off) }
        val first = e.recs.firstOrNull()?.scale
        return FxOpenUi(e.slot, e.name, w.fx.usesText(e, c.pl, 8), e.changed, e.off, groups(e.data, "Kelompok"), first?.let { Math.round(it * 100).toInt() }, w.fx.sizeOf(e) != null, w.fx.reach(e), layers, w.fx.textures(c, e).map(Studio::short))
    }
    override fun open(slot: Int) {
        val c = C ?: return; val e = c.bySlot(slot) ?: return; val w = work() ?: return
        sel = e; ui.group = 0; ui.big = null; ui.swap = null; src = null
        ui.open = openUi(w, c, e); draw()
    }
    private fun shut() { sel = null; from = null; src = null; ui.open = null; ui.big = null; ui.swap = null; ui.group = 0; bigOf = null }
    override fun close() { shut(); draw() }
    override fun setGroup(mask: Long) { ui.group = mask; draw() }
    override fun texture(name: String) { val c = C ?: return; vm.texture(name, Effects.paths(c.pl)[0]) }

    // ---------------------------------------------------------------------------------------------- the colour controls
    override fun setForm(f: FxForm) { ui.form = f; draw() }
    /** back to "nothing changes"; the colour chosen last stays at hand. After a change too: what one sees then is what the mod holds */
    override fun resetForm() { ui.form = FxForm(tint = ui.form.tint); draw() }

    // ---------------------------------------------------------------------------------------------- pictures
    private val wanted = LinkedHashSet<Int>()
    private val drawn = HashMap<Int, Pair<ByteArray, FxForm>>()
    private var cardRun: Job? = null; private var bigRun: Job? = null
    private var bigOf: List<Any?>? = null
    override fun need(slot: Int) { wanted.add(slot); drawCards() }
    override fun drop(slot: Int) { wanted.remove(slot) }

    /** the pictures follow the controls: the open effect, or the cards one sees when none is open */
    private fun draw() { if (sel != null) drawBig() else drawCards() }
    private fun drawCards() {
        if (cardRun?.isActive == true) return
        cardRun = scope.launch {
            while (shown && sel == null) {
                val c = C ?: break; val w = work() ?: break; val f = ui.form.let { if (it.op.neutral) FxForm() else it }
                val e = c.list.firstOrNull { it.slot in wanted && drawn[it.slot].let { d -> d == null || d.first !== it.data || d.second != f } } ?: break
                val pic = picture { val d = FxEdit.recolour(e.data, f.op); val p = w.own; p.arcs = listOf(c.def, w.battle()); FxPic(FxCanvas.paint(p.pieces(d, CARD_W, CARD_H), CARD_W, CARD_H).asImageBitmap(), FxPainter.mainColours(d).map { (it[0] shl 16) or (it[1] shl 8) or it[2] }) }
                if (C !== c) continue
                drawn[e.slot] = e.data to f; if (pic != null) ui.pics[e.slot] = pic
            }
        }
    }
    private fun drawBig() {
        if (bigRun?.isActive == true) return
        bigRun = scope.launch {
            while (shown) {
                val e = sel ?: break; val c = C ?: break; val w = work() ?: break; val f = ui.form; val x = src; val other = from; val mask = (if (x != null) ui.swap?.pick else ui.group)?.takeIf { it != 0L } ?: FxEdit.ALL
                val key = listOf(e.data, f, x?.data, mask); if (same(key, bigOf)) break
                val got = picture {
                    val p = if (x != null && other != null && other.pl != c.pl) w.other.also { it.arcs = listOf(other.def, w.battle()) } else w.own.also { it.arcs = listOf(c.def, w.battle()) }
                    val q = p.pieces(FxEdit.recolour(x?.data ?: e.data, f.op), BIG_W, BIG_H, mask); FxCanvas.paint(q, BIG_W, BIG_H).asImageBitmap() to q.isEmpty()
                }
                if (sel !== e) continue
                bigOf = key; if (got != null) { ui.big = got.first; ui.bigEmpty = got.second }
            }
        }
    }
    private fun same(a: List<Any?>, b: List<Any?>?) = b != null && a.indices.all { if (a[it] is ByteArray) a[it] === b[it] else a[it] == b[it] }
    /** a picture that can't be drawn is left out; it is only a preview */
    private suspend fun <T> picture(f: () -> T): T? = try { withContext(vm.worker) { f() } } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("Efek", "picture", e); null }

    // ---------------------------------------------------------------------------------------------- into the mod
    /** f: on the studio's thread, returns the label (null: nothing to do) */
    private fun change(colour: Boolean, f: (Work, FxChar) -> String?) {
        val c = C ?: return; val w = work() ?: return
        vm.op("Menyimpan efek…", "Efek tidak bisa disimpan") {
            // two quick taps: the second one starts from what the first one made
            val now = if (stamp == w.s.history.version) c else w.fx.read(c.pl)
            val label = f(w, now)
            withContext(main) {
                if (label != null) { if (colour) ui.form = FxForm(tint = ui.form.tint); vm.edited(label) }
                load()
            }
        }
    }
    private fun one(colour: Boolean = true, f: (Work, FxChar, FxEntry) -> String?) { val path = (sel ?: return).path; change(colour) { w, c -> c.list.firstOrNull { it.path == path }?.let { f(w, c, it) } } }

    override fun applyAll() {
        val f = ui.form; if (f.op.neutral) { vm.toast("Atur warnanya dulu."); return }
        change(true) { w, c -> val (label, more) = w.fx.recolourAll(c, f); more?.let { vm.toast(it) }; label }
    }
    override fun apply() {
        val f = ui.form; if (f.op.neutral) { vm.toast("Atur warnanya dulu."); return }
        one { w, c, e -> w.fx.recolour(c, e, f) }
    }
    override fun turn(on: Boolean) = one(false) { w, c, e -> w.fx.turn(c, e, on) }
    override fun restore() = one(false) { w, c, e -> w.fx.restore(c, e) }
    override fun resize(percent: Int) = one(false) { w, c, e -> w.fx.resize(c, e, percent) ?: run { vm.toast("Ukurannya sudah segitu."); null } }
    override fun layerColour(i: Int, rgb: Int) = one(false) { w, c, e -> FxPainter.layersOf(e.data).getOrNull(i)?.let { w.fx.layerColour(c, e, it, rgb) } }
    override fun showLayer(i: Int, on: Boolean) = one(false) { w, c, e -> FxPainter.layersOf(e.data).getOrNull(i)?.let { w.fx.showLayer(c, e, it, on) } }

    // ---------------------------------------------------------------------------------------------- another effect in its place
    override fun openSwap(on: Boolean) {
        if (!on) { ui.swap = null; from = null; src = null; draw(); return }
        val c = C ?: return; swapFrom(c.pl)
    }
    override fun swapChar(pl: String) = swapFrom(pl)
    private fun swapFrom(pl: String) {
        val c = C ?: return; val w = work() ?: return; val e = sel ?: return
        if (pl == c.pl) { offer(c, w, e); return }
        ui.swap = FxSwapUi(pl, emptyList(), -1, emptyList(), 0, "Membaca efek ${Chars.name(pl)}…"); src = null; from = null; draw()
        vm.op("Membaca efek…", "Efek tidak bisa dibaca") {
            val o = w.fx.read(pl)
            withContext(main) { if (sel?.path == e.path && ui.swap?.char == pl) offer(o, w, e) }
        }
    }
    private fun offer(o: FxChar, w: Work, e: FxEntry) {
        from = o
        val list = o.list.filter { !(o.pl == ui.pl && it.slot == e.slot) }.map { it.slot to "${it.name} · ${w.fx.usesText(it, o.pl, 2)}" }
        ui.swap = FxSwapUi(o.pl, list, -1, emptyList(), 0, ""); list.firstOrNull()?.let { swapEffect(it.first) }
    }
    override fun swapEffect(slot: Int) {
        val o = from ?: return; val x = o.bySlot(slot) ?: return; val u = ui.swap ?: return
        src = x; ui.swap = FxSwapUi(u.char, u.effects, slot, groups(x.data, "Hanya kelompok"), 0, "${x.name} dari ${Chars.name(o.pl)}"); draw()
    }
    override fun swapGroup(mask: Long) { val u = ui.swap ?: return; ui.swap = FxSwapUi(u.char, u.effects, u.slot, u.groups, mask, u.about); draw() }
    override fun swap() {
        val o = from ?: return; val x = src ?: return; val pick = ui.swap?.pick ?: 0; val f = ui.form
        ui.swap = null; from = null; src = null
        one { w, c, e -> w.fx.swap(c, e, o, x, pick, f) }
    }

    private companion object { const val CARD_W = 224; const val CARD_H = 168; const val BIG_W = 624; const val BIG_H = 360 }
}
