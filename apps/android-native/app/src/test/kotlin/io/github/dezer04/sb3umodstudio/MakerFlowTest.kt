package io.github.dezer04.sb3umodstudio

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import app.cash.paparazzi.Paparazzi
import io.github.dezer04.sb3umodstudio.core.CharCore
import io.github.dezer04.sb3umodstudio.core.DraftStore
import io.github.dezer04.sb3umodstudio.core.Expert
import io.github.dezer04.sb3umodstudio.core.FolderGame
import io.github.dezer04.sb3umodstudio.core.Game
import io.github.dezer04.sb3umodstudio.core.Motion
import io.github.dezer04.sb3umodstudio.core.Moves
import io.github.dezer04.sb3umodstudio.core.Rgba
import io.github.dezer04.sb3umodstudio.core.RmdModel
import io.github.dezer04.sb3umodstudio.core.Sb3umod
import io.github.dezer04.sb3umodstudio.core.Simplifier
import io.github.dezer04.sb3umodstudio.core.VerifyRun
import io.github.dezer04.sb3umodstudio.maker.MakerArt
import io.github.dezer04.sb3umodstudio.maker.Pembuat
import io.github.dezer04.sb3umodstudio.ui.MakerUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors

/** The Buat Karakter page at work with the player's game files (-Dsb3u.files): from an empty list to a finished file, and back again. Paparazzi gives the bitmaps. */
class MakerFlowTest {
    @get:Rule val paparazzi = Paparazzi()

    /** what the page did to the 3D view */
    private class FakeStage : Pembuat.Stage {
        @Volatile var model: RmdModel? = null; val shown = java.util.concurrent.atomic.AtomicInteger(); val painted = java.util.Collections.synchronizedList(ArrayList<String>())
        @Volatile var held: List<Pair<RmdModel, Int>> = emptyList(); @Volatile var heldTex: Map<String, Rgba> = emptyMap(); val holds = java.util.concurrent.atomic.AtomicInteger()
        @Volatile var plays = false; @Volatile var far = 1.0; @Volatile var figure = true
        override fun show(m: RmdModel, tex: Map<String, Rgba>, idle: Motion?, fit: Boolean) { assertNotNull(idle); assertTrue(tex.isNotEmpty()); model = m; held = emptyList(); plays = false; if (fit) far = 1.0; shown.incrementAndGet() }
        override fun paint(name: String, t: Rgba) { painted.add(name) }
        override fun hold(list: List<Pair<RmdModel, Int>>, tex: Map<String, Rgba>) { held = list; heldTex = tex; holds.incrementAndGet() }
        override fun putDown() { held = emptyList() }
        override fun move(m: Motion?, play: Boolean) { plays = play }
        override fun back(f: Double) { far *= f }
        /** a figure of 200 x 800 in a picture of 600 x 1100 */
        override suspend fun photo(): Rgba { val px = ByteArray(600 * 1100 * 4); if (figure) for (y in 150 until 950) for (x in 180 until 380) { val o = (y * 600 + x) * 4; px[o] = 90; px[o + 1] = 40; px[o + 2] = (y / 5).toByte(); px[o + 3] = -1 }; return Rgba(px, 600, 1100) }
    }

    @Test fun aCharacter() {
        val root = System.getProperty("sb3u.files")?.let(::File)?.takeIf { File(it, "nativeWii").isDirectory }; assumeTrue("game files not found (sb3u.files)", root != null)
        val dll = File(System.getProperty("sb3u.meshdll") ?: "-"); assumeTrue("the simplifier's PC build is missing: $dll", dll.exists()); Simplifier.loader = { System.load(dll.absolutePath) }
        val main = Executors.newSingleThreadExecutor { Thread(it, "main-test").apply { isDaemon = true } }.asCoroutineDispatcher()
        val work = Executors.newSingleThreadExecutor { Thread(it, "work-test").apply { isDaemon = true } }.asCoroutineDispatcher()
        val dir = kotlin.io.path.createTempDirectory("karakter").toFile(); val store = DraftStore(dir)
        val scope = CoroutineScope(main + SupervisorJob()); val ui = MakerUi(); val g = FolderGame(root!!, true); val stage = FakeStage()
        val said = java.util.Collections.synchronizedList(ArrayList<String>()); val wrong = java.util.Collections.synchronizedList(ArrayList<Throwable>())
        var file: Pair<String, ByteArray>? = null; var chosen: Pair<String, ByteArray>? = null; var asked = ""; var busy = 0
        val p = Pembuat(ui, scope, store, object : Pembuat.Link {
            override val game: Game get() = g
            override val worker get() = work
            override val stage get() = stage
            override val maxView get() = 512
            override val author get() = "Penguji "
            override fun toast(text: String, err: Boolean) { said.add(text) }
            override fun op(busy0: String, errPrefix: String, block: suspend () -> Unit) = scope.launch {
                busy++; try { withContext(work) { block() } } catch (e: CancellationException) { throw e } catch (e: IllegalArgumentException) { said.add(e.message ?: "") } catch (e: Throwable) { wrong.add(e) } finally { busy-- } }
            override fun progress(text: String) {}
            override fun ask(title: String, text: String, ok: String, onOk: () -> Unit) { asked = "$title|$text|$ok"; onOk() }
            override fun pick(mimes: Array<String>, busy: String, errPrefix: String, got: suspend (String, ByteArray) -> Unit) { val (n, b) = chosen!!; op(busy, errPrefix) { got(n, b) } }
            override fun save(name: String, mime: String, bytes: ByteArray, done: () -> Unit) { file = name to bytes; scope.launch { done() } }
            override fun switched(on: Boolean) {}
        }, main, work)
        /** do something on the main thread, then wait until the screen says so and nothing is at work */
        fun step(name: String, act: () -> Unit = {}, until: () -> Boolean) = runBlocking {
            withContext(main) { act() }
            val end = System.nanoTime() + 40_000_000_000L
            while (!withContext(main) { busy == 0 && until() }) { assertTrue("$name: ${wrong.firstOrNull()?.stackTraceToString() ?: "nothing happened"} $said", System.nanoTime() < end && wrong.isEmpty()); Thread.sleep(10) }
        }
        /** to look at afterwards: app/build/maker-flow */
        fun look(name: String, p: ImageBitmap?) { val f = File("build/maker-flow").apply { mkdirs() }; p?.asAndroidBitmap()?.let { b -> File(f, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } }
        try {
            // an empty list, a new character, its general on the stage
            step("enter", { p.enter() }) { ui.list?.isEmpty() == true && ui.faces.size == CharCore.FIRST_BASES.size }
            step("new", { p.create() }) { stage.shown.get() == 1 && ui.info?.base == 23 }
            assertEquals("Penguji", ui.d!!.author); assertEquals("belum diisi", ui.sums["name"]); assertEquals("belum lengkap", ui.sums["check"]!!.substringAfter(' ')); assertTrue(ui.parts.any { it.second == "Bawahan" })
            assertTrue(ui.fxOthers.size > 20 && ui.fxOthers.none { it.first == 23 })
            step("another general", { p.setBase(2) }) { stage.shown.get() == 2 && ui.info?.base == 2 }
            step("the name", { p.next(1); p.edit { it.copy(name = "Kaze Rin", army = "Angin") } }) { ui.sums["name"] == "Kaze Rin" && ui.d!!.step == "name" }

            // colours, the weapon
            step("look", { p.next(1) }) { ui.d!!.step == "colour" }
            val part = ui.parts[0].first
            step("a colour", { p.setColour(part, Pembuat.PART.copy(on = true)) }) { stage.painted.isNotEmpty() && ui.sums["colour"] == "1 bagian" }
            step("weapon", { p.next(1) }) { stage.held.isNotEmpty() }
            assertEquals(1.3, stage.far, 1e-9); val before = stage.heldTex; val n = stage.holds.get()
            step("its colour", { p.setWeaponColour(Pembuat.WEAPON.copy(on = true)) }) { stage.holds.get() > n && ui.sums["weapon"] == "diwarnai" }
            assertTrue("the weapon's pictures", stage.heldTex.any { (k, v) -> !v.rgba.contentEquals(before.getValue(k).rgba) })

            // the photo, the face, the crest
            step("pictures", { p.next(1) }) { ui.grid != null && stage.held.isEmpty() }
            assertEquals(1.0, stage.far, 1e-9)
            step("nothing to see", { stage.figure = false; said.clear(); p.photo() }) { said == listOf("Model belum tampil.") }
            val blank = ui.grid; step("a photo", { stage.figure = true; p.photo() }) { ui.d!!.photo && ui.sums["picture"] == "sudah ada" && ui.grid !== blank }
            val cg = ui.d!!.cg!!; assertEquals(512, cg.w); fun a(x: Int, y: Int) = cg.rgba[(y * 512 + x) * 4 + 3].toInt() and 255
            assertEquals(255, a(256, 420)); assertEquals(255, a(256, 40)); assertEquals(0, a(256, 430)); assertEquals(0, a(150, 300)); assertEquals(94.0, ui.d!!.faceBox.s, 0.0)
            look("daftar", ui.grid); look("besar", ui.big); look("wajah", ui.bust); ui.faces.forEach { (b, p) -> look("asal-$b", p) }
            val big = ui.big; step("the face moves", { p.setFace(ui.d!!.faceBox.copy(s = 160.0)) }) { ui.big !== big && ui.bust != null }
            assertFalse(CharCore.ownThings(ui.d!!))

            // strength, partner
            step("strength", { p.next(1); p.strength("health", "strong") }) { ui.d!!.strength.health == "strong" && ui.now.getValue("health") > ui.info!!.hp }
            step("own numbers", { p.expert(Expert(hp = 30000.0)) }) { ui.sums["strength"] == "angka sendiri" }
            step("a step again", { p.strength("health", "normal") }) { ui.d!!.expert == null && ui.sums["strength"] == "sama" }
            step("a partner", { p.edit { it.copy(ally = 14) } }) { ui.d!!.ally == 14 }

            // skills and effects
            step("skills", { p.next(1) }) { ui.fxPics.size == 4 }
            val k = Moves.SKILLS[0]; val other = Moves.offers(2, k, listOf(k))[0].first { it != k }; val m = Moves.plain(2)
            step("another skill", { p.setMoves(m.copy(skills = m.skills + (k to listOf(other))), other) }) { stage.plays && ui.sums["moves"] == "jurus diubah" }
            val pics = ui.fxPics
            step("all effects", { p.fxAll(Pembuat.EFFECTS.copy(on = true, hue = 120.0)) }) { ui.sums["moves"] == "jurus dan efek diubah" && ui.fxPics.size == 4 && ui.fxPics.all { (g, v) -> v !== pics[g] } }
            step("one its own", { p.fxGroup("ougi", "own") }) { ui.d!!.fx!!.groups["ougi"]?.on == true }
            step("another general's", { p.fxGroup("square", "8") }) { ui.d!!.fx!!.from["square"] == 8 }
            step("all of it drawn", { }) { ui.fxPics.size == 4 }; ui.fxPics.forEach { (g, p) -> look("efek-$g", p) }; pics.forEach { (g, p) -> look("efek-asli-$g", p) }
            step("the game's", { p.fxGroup("ougi", "game") }) { ui.d!!.fx!!.groups["ougi"]?.on == false }

            // the check, the file, what the check says about it
            step("check", { p.next(1) }) { ui.check.none { it.level == "stop" } && ui.sums["check"] == "siap" && !stage.plays }
            step("the file", { p.save() }) { ui.saved != null }
            val (name, bytes) = file!!; assertTrue(name, Regex("kaze-rin-[0-9a-z]{4}-1\\.0\\.sb3umod").matches(name)); assertEquals(name, ui.saved!!.first)
            val pkg = Sb3umod.readPackage(bytes); val ch = (pkg.manifest["characters"] as List<*>)[0] as Map<*, *>; assertEquals(2, (ch["base"] as Number).toInt())
            assertEquals("ok", VerifyRun.run(bytes, g).verdict)

            // own files: what one gets for Blender goes back in
            step("the general for Blender", { file = null; p.original(false) }) { file?.first == "ishida-mitsunari.glb" }
            chosen = "badanku.glb" to file!!.second
            step("an own body", { p.step("colour"); p.shape(false, true) }) { ui.wantModel }
            val seen = stage.shown.get()
            step("chosen", { p.pickFile(false) }) { ui.d!!.model?.file == "badanku.glb" && stage.shown.get() > seen && ui.modelInfo.endsWith("segitiga di game") }
            assertNull(ui.saved); assertEquals("model sendiri", ui.sums["colour"]); assertTrue(ui.notes.none { it.level == "stop" }); assertTrue(CharCore.ownThings(ui.d!!))
            step("on the body", { p.addToBody(true) }) { ui.sums["colour"] == "badan + modelku" && !ui.ownColours }
            step("not a model", { chosen = "salah.glb" to ByteArray(200) { it.toByte() }; p.pickFile(false) }) { ui.notes.any { it.of == "model" && it.level == "stop" } }
            step("stopped", { p.step("check") }) { ui.check.any { it.level == "stop" } }
            step("without it", { p.step("colour"); p.shape(false, false) }) { ui.d!!.model == null && ui.notes.isEmpty() && !ui.wantModel }
            assertEquals("Hapus modelmu dari karakter ini?|salah.glb|Hapus", asked)
            step("a weapon", { file = null; p.original(true) }) { file?.first == "ishida-mitsunari-senjata.glb" }
            step("an own weapon", { chosen = "pedangku.glb" to file!!.second; p.step("weapon"); p.pickFile(true) }) { ui.d!!.weapon.own != null && ui.weaponInfo.endsWith("segitiga di game") && stage.held.isNotEmpty() }
            assertEquals("senjata sendiri", ui.sums["weapon"])

            // back to the list and in again, as after the app was closed
            step("the list", { p.home() }) { ui.d == null && ui.list?.size == 1 }
            val e = ui.list!![0]; assertEquals("Kaze Rin", e.name); assertEquals(2, e.base); assertTrue(File(dir, e.key + "/weapon.glb").length() > 1000)
            step("open again", { ui.maker(); p.open(e.key) }) { ui.d?.name == "Kaze Rin" && ui.d!!.step == "weapon" && stage.held.isNotEmpty() }
            val d = ui.d!!; assertEquals(8, d.fx!!.from["square"]); assertEquals(listOf(other), d.moves!!.skills[k]); assertTrue(d.photo); assertArrayEq(cg.rgba, d.cg!!.rgba); assertTrue(d.modId.startsWith("kaze-rin-"))
            step("a file that is gone", { p.home(); }) { ui.d == null && ui.list != null }
            assertTrue(File(dir, e.key + "/weapon.glb").delete())
            step("says so", { said.clear(); p.open(e.key) }) { ui.d != null && ui.d!!.weapon.own == null && said.any { "pedangku.glb" in it } }
            step("another general again", { p.setBase(22) }) { ui.info?.base == 22 && ui.d!!.colours.isEmpty() && ui.d!!.moves == null && ui.d!!.fx == null && ui.d!!.cg == null }
            step("gone", { p.home() }) { ui.d == null }
            step("deleted", { p.delete(ui.list!![0]) }) { ui.list!!.isEmpty() }
            assertEquals("Hapus \"Kaze Rin\"?|Tidak bisa dikembalikan.|Hapus", asked); assertEquals(0, dir.list()!!.size)
            assertEquals(wrong.toString(), 0, wrong.size)
        } finally { scope.cancel(); main.close(); work.close(); dir.deleteRecursively() }
    }
    private fun MakerUi.maker() { d = null; info = null }
    private fun assertArrayEq(a: ByteArray, b: ByteArray) = assertTrue("same picture", a.contentEquals(b))

    /** colours as hue and strength and back; the letters drawn in the place they have */
    @Test fun art() {
        for (rgb in listOf(0xff0000, 0x00ff00, 0x3a7bff, 0x808080, 0xffd34d)) { val (h, s) = MakerArt.hueSat(rgb); assertEquals(h to s, MakerArt.hueSat(MakerArt.rgb(h, s))) }
        assertEquals(210.0 to 1.2, MakerArt.hueSat(MakerArt.rgb(210.0, 1.2)))
        fun ink(p: Rgba): List<Int> { var x0 = p.w; var y0 = p.h; var x1 = -1; var y1 = -1; for (y in 0 until p.h) for (x in 0 until p.w) if (p.rgba[(y * p.w + x) * 4 + 3].toInt() != 0) { x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y) }; return listOf(x0, y0, x1, y1) }
        val a = ink(MakerArt.text("Kaze Rin", 512, 64, false)); assertTrue("$a", a[0] in 100..220 && a[2] in 292..412 && a[1] >= 0 && a[3] in 40..63)
        val b = ink(MakerArt.text("Seorang jenderal dengan nama yang panjang sekali", 512, 64, false)); assertTrue("$b", b[0] >= 0 && b[2] <= 511 && b[2] - b[0] > 440)
        val c = ink(MakerArt.text("Rin", 32, 128, true)); assertTrue("$c", c[1] >= 0 && c[3] <= 127 && c[3] - c[1] > 60)
    }
}
