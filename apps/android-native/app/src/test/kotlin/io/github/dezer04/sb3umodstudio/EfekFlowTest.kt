package io.github.dezer04.sb3umodstudio

import app.cash.paparazzi.Paparazzi
import io.github.dezer04.sb3umodstudio.core.FolderGame
import io.github.dezer04.sb3umodstudio.core.studio.Effects
import io.github.dezer04.sb3umodstudio.core.studio.Studio
import io.github.dezer04.sb3umodstudio.fx.Efek
import io.github.dezer04.sb3umodstudio.ui.FxUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors

/** The Efek panel at work with the player's game files (-Dsb3u.files): what its buttons do to the screen and to the mod. Paparazzi gives the bitmaps. */
class EfekFlowTest {
    @get:Rule val paparazzi = Paparazzi()

    @Test fun aSession() {
        val root = System.getProperty("sb3u.files")?.let(::File)?.takeIf { File(it, "nativeWii").isDirectory }; assumeTrue("game files not found (sb3u.files)", root != null)
        val main = Executors.newSingleThreadExecutor { Thread(it, "main-test").apply { isDaemon = true } }.asCoroutineDispatcher()
        val work = Executors.newSingleThreadExecutor { Thread(it, "work-test").apply { isDaemon = true } }.asCoroutineDispatcher()
        val scope = CoroutineScope(main + SupervisorJob()); val ui = FxUi(); val s = Studio(FolderGame(root!!, true))
        val said = ArrayList<String>(); val wrong = ArrayList<Throwable>(); var roomy = false; var asked = ""
        val e = Efek(ui, scope, object : Efek.Link {
            override val studio get() = s
            override var char: String? = "pl000"
            override val worker get() = work
            override fun toast(text: String, err: Boolean) { said.add(text) }
            override fun op(busy: String, errPrefix: String, block: suspend () -> Unit) = scope.launch { try { withContext(work) { block() } } catch (x: kotlinx.coroutines.CancellationException) { throw x } catch (x: Throwable) { wrong.add(x) } }
            override fun edited(what: String) { said.add(what) }
            override fun texture(name: String, arc: String) { asked = "$arc|$name" }
            override fun roomy(on: Boolean) { roomy = on }
        }, main)
        /** do something on the main thread, then wait until the screen says so */
        fun step(name: String, act: () -> Unit = {}, until: () -> Boolean) = runBlocking {
            withContext(main) { act() }
            val end = System.nanoTime() + 20_000_000_000L
            while (!withContext(main) { until() }) { assertTrue("$name: ${wrong.firstOrNull()?.stackTraceToString() ?: "nothing happened"}", System.nanoTime() < end && wrong.isEmpty()); Thread.sleep(10) }
        }
        try {
            step("enter", { e.enter() }) { ui.cards != null && ui.chars.size == 30 }
            assertTrue(roomy); assertEquals("pl000", ui.pl); assertEquals("${ui.cards!!.size} efek", ui.count)
            val slots = ui.cards!!.map { it.slot }; val first = slots[0]
            step("cards in sight", { slots.take(6).forEach { e.need(it) } }) { ui.pics.size == 6 }
            val before = ui.pics[first]
            step("the cards follow the colour", { e.drop(slots[5]); e.setForm(ui.form.copy(mode = "tint", tint = 0x35d06a)) }) { ui.pics[first] !== before && ui.pics[slots[4]]!!.dots.none { d -> (d and 255) > ((d shr 8) and 255) + 32 } }
            assertTrue(s.edits.isEmpty())
            step("every effect", { e.applyAll() }) { ui.count.endsWith("${slots.size} diubah") }
            assertEquals("hue", ui.form.mode); assertEquals(0x35d06a, ui.form.tint); assertTrue(said.toString(), said.any { it.startsWith("Semua efek Date Masamune") }); assertEquals(1, s.history.undo.size)
            step("undo from elsewhere", { runBlocking { withContext(work) { s.history.undo() } }; e.refresh(setOf(Effects.paths("pl000")[0])) }) { "diubah" !in ui.count }

            step("one effect", { slots.take(5).forEach { e.drop(it) }; e.open(first) }) { ui.open != null && ui.big != null }
            assertFalse(ui.bigEmpty); assertFalse(ui.open!!.changed); assertTrue(ui.open!!.layers.isNotEmpty())
            step("nothing to do", { said.clear(); e.apply() }) { said == listOf("Atur warnanya dulu.") }
            var big = ui.big
            step("the picture follows", { e.setForm(ui.form.copy(hue = 90)) }) { ui.big !== big }
            step("its colour", { e.apply() }) { ui.open!!.changed && ui.form.hue == 0 }
            step("off", { e.turn(false) }) { ui.open!!.off && ui.bigEmpty }
            step("on", { e.turn(true) }) { !ui.open!!.off && !ui.bigEmpty }
            // two quick taps both count
            val two = ui.open!!.layers.take(2); step("two layers off", { two.forEach { e.showLayer(it.i, false) } }) { ui.open!!.layers.count { !it.on } >= minOf(2, two.size) }
            step("a layer's colour", { said.clear(); e.layerColour(0, 0x123456) }) { ui.open!!.layers.any { it.color == 0x123456 } }

            step("in its place", { e.openSwap(true) }) { ui.swap?.effects?.isNotEmpty() == true && ui.swap!!.char == "pl000" }
            assertTrue(ui.swap!!.effects.none { it.first == first }); big = ui.big
            step("another character's", { e.swapChar("pl008") }) { ui.swap?.char == "pl008" && ui.swap!!.slot >= 0 && ui.big !== big }
            val n = s.edits.getValue(Effects.paths("pl000")[0]).members.size
            step("swapped", { said.clear(); e.swap() }) { ui.swap == null && said.any { "diganti: " in it && it.endsWith("Fuma Kotaro") } && ui.open != null }
            assertTrue("its pictures came along", s.edits.getValue(Effects.paths("pl000")[0]).members.size >= n)
            step("back to the game's", { e.restore() }) { ui.open!!.changed.not() }
            step("nothing left in the mod") { s.edits.isEmpty() }

            step("back to the list", { e.close() }) { ui.open == null }
            step("another character", { e.setChar("pl008") }) { ui.pl == "pl008" && !ui.cards.isNullOrEmpty() }
            assertTrue(ui.pics.isEmpty())
            val i = ui.cards!![0].slot; step("its texture", { e.open(i); ui.open!!.textures.firstOrNull()?.let(e::texture) }) { ui.big != null }
            if (ui.open!!.textures.isNotEmpty()) assertEquals(Effects.paths("pl008")[0] + "|" + ui.open!!.textures[0], asked)
            step("away and back", { e.hidden(); e.enter() }) { ui.pl == "pl008" }        // the character chosen here stays
            step("another game", { e.hidden(); e.reset() }) { ui.cards == null && ui.open == null && ui.pl == null }
            assertFalse(roomy); assertEquals(wrong.toString(), 0, wrong.size)
        } finally { scope.cancel(); main.close(); work.close() }
    }
}
