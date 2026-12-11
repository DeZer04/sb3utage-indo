package io.github.dezer04.sb3umodstudio.core

import io.github.dezer04.sb3umodstudio.core.gl.GimmickClock
import io.github.dezer04.sb3umodstudio.core.gl.MapCamera
import io.github.dezer04.sb3umodstudio.core.gl.MapCull
import io.github.dezer04.sb3umodstudio.core.gl.MapLights
import io.github.dezer04.sb3umodstudio.core.gl.MapBuild
import io.github.dezer04.sb3umodstudio.core.gl.MapPart
import io.github.dezer04.sb3umodstudio.core.gl.MapRay
import io.github.dezer04.sb3umodstudio.core.gl.MaterialState
import io.github.dezer04.sb3umodstudio.core.gl.PartInfo
import io.github.dezer04.sb3umodstudio.core.gl.Three
import io.github.dezer04.sb3umodstudio.core.gl.ViewerMaterial
import org.junit.Test

class MapViewTest {
    private val game by lazy { FolderGame(Golden.root!!, true) }
    private fun r6(a: DoubleArray) = a.map { JsMath.round(it * 1e6) / 1e6 }

    /** a mesh's bounding sphere (three.js computeBoundingSphere: the box centre, the largest distance to it) */
    private fun sphere(pos: FloatArray): Pair<DoubleArray, Double> {
        val b = io.github.dezer04.sb3umodstudio.core.gl.Box3().ofPositions(pos); val c = b.center()
        var m = 0.0; var i = 0
        while (i + 2 < pos.size) { val dx = pos[i] - c[0]; val dy = pos[i + 1] - c[1]; val dz = pos[i + 2] - c[2]; m = maxOf(m, dx * dx + dy * dy + dz * dz); i += 3 }
        return c to Math.sqrt(m)
    }

    /** placed meshes against three.js: the joined bounding sphere and the Raycaster's first hit, per material side */
    private fun rayCase(): Any {
        var seed = 7.0
        fun rnd(): Double { seed = (seed * 16807) % 2147483647; return seed / 2147483647 }
        val pos = FloatArray(180); for (i in 0 until 180) pos[i] = ((rnd() - 0.5) * 400).toFloat()
        val geo = Geometry(pos, null, null, null, null, IntArray(240), FloatArray(240), IntArray(60) { it }, IntArray(0))
        val mats = (0 until 5).map { k ->
            val t = doubleArrayOf((rnd() - 0.5) * 3000, rnd() * 500, (rnd() - 0.5) * 3000)
            val ax = Three.normalize(rnd() - 0.5, rnd() - 0.5, rnd() - 0.5); val ang = rnd() * 6
            val s = StrictMath.sin(ang / 2); val q = doubleArrayOf(ax[0] * s, ax[1] * s, ax[2] * s, StrictMath.cos(ang / 2))
            val sc = doubleArrayOf((0.5 + rnd()) * (if (k == 3) -1 else 1), 0.5 + rnd(), 0.5 + rnd())
            MapData.compose(t, q, sc)
        }
        val rays = (0 until 30).map { r ->
            val o = doubleArrayOf((rnd() - 0.5) * 6000, 200 + rnd() * 3000, (rnd() - 0.5) * 6000)
            val m = mats[r % 5]
            val tg = doubleArrayOf(m[12] + (rnd() - 0.5) * 300, m[13] + (rnd() - 0.5) * 300, m[14] + (rnd() - 0.5) * 300)
            o to Three.normalize(tg[0] - o[0], tg[1] - o[1], tg[2] - o[2])
        }
        val placed = mats.map { m -> DoubleArray(16) { m[it].toFloat().toDouble() } }      // instanceMatrix is a Float32Array
        fun r3(v: Double) = JsMath.round(v * 1e3) / 1e3
        return (0..2).map { side ->
            val (c, r) = MapBuild.instancedSphere(pos, placed)
            val mat = ViewerMaterial(false, "", MaterialState(side, false, 1, 204, 205, 100, true, true, 3), 0, emptyList())
            val part = MapPart("prop", PartInfo("", ""), geo, null, null, mat, emptyMap(), placed, c, r, 0)
            jo("sphere" to listOf(r6(c), JsMath.round(r * 1e6) / 1e6), "hits" to rays.map { (o, d) ->
                MapRay.cast(o, d, listOf(part)) { true }?.let { h -> listOf(h.instance, h.face, r3(h.distance), h.point.map { r3(it) }) }
            })
        }
    }

    /** a whole stage built for the GPU: parts, placements, near / far pairs, gimmicks, the start camera's ray */
    @Test fun mapBuild() {
        org.junit.Assume.assumeTrue(Golden.root != null)
        for ((st, mission) in listOf("st005" to "m005", "st020" to "m020")) {
            val stage = MapScene.stages(game).first { it.id == st }
            val sc = MapScene.load(game, stage, mission, true, true)
            val b = MapBuild.build(sc, true)
            val kinds = b.parts.groupingBy { it.kind }.eachCount()
            val placedProps = b.parts.filter { it.kind == "prop" }.sumOf { it.placements?.size ?: 0 }
            println("$st/$mission: ${b.parts.size} parts $kinds, ${b.textures.size} textures, ${b.lods.size} LOD pairs, ${b.anims.size} gimmicks, " +
                "props ${b.propCount}, soldiers ${b.soldierCount}, officers ${b.officerCount}, skies ${b.skies.size}")
            org.junit.Assert.assertEquals(sc.props.sumOf { it.placements.size }, b.propCount)
            org.junit.Assert.assertTrue(placedProps >= b.propCount)
            org.junit.Assert.assertTrue(b.parts.all { it.radius >= 0 && it.center.all { v -> v.isFinite() } })
            org.junit.Assert.assertTrue(b.parts.filter { it.material != null }.all { p -> p.tex.values.all { b.textures.containsKey(it) } })
            // gimmicks move: a second of animation changes their positions
            for (a in b.anims) { val before = a.positions.map { it.copyOf() }; for (k in 0 until 60) a.step(1 / 60.0, b.parts)
                println("  gimmick ${b.parts[a.parts[0]].info.rmd.substringAfterLast('\\')}: ${a.motion.frames} f, moved ${a.positions.indices.count { !a.positions[it].contentEquals(before[it]) }}/${a.positions.size}") }
            // the start camera: from the player's head backwards, stopped by walls
            val start = sc.start!!
            val head = doubleArrayOf(start.pos[0][0].toDouble(), start.pos[0][1] + 170.0, start.pos[0][2].toDouble())
            val cam = MapCamera(); cam.toStart(start) { from, want -> MapRay.nudge(b.parts, from, want) }
            println("  start camera ${cam.position.map { JsMath.round(it) }} (head ${head.map { JsMath.round(it) }})")
            // looking straight down from above the start hits the ground under the player
            val hit = MapRay.cast(doubleArrayOf(head[0], head[1] + 5000, head[2]), doubleArrayOf(0.0, -1.0, 0.0), b.parts) { it.kind == "map" }
            println("  ground under the start: ${hit?.point?.map { JsMath.round(it) }} (part ${hit?.part})")
            org.junit.Assert.assertNotNull(hit)
        }
    }

    @Test fun mapView() = Golden.check("mapview") { id ->
        when (id) {
            "cull" -> {
                val cam = MapCamera(); cam.near = 20.0
                val centres = (0 until 40).map { i -> doubleArrayOf(10000.0 + (i % 8) * 2500, 100.0 * i, 12000.0 + (i / 8) * 4000) }
                val kinds = listOf("prop", "soldier", "map", "sky")
                val path = ArrayList<Any?>()
                for (k in 0 until 6) {
                    cam.position[0] = 9000.0 + k * 4000; cam.position[1] = 2000.0; cam.position[2] = 10000.0 + k * 3000
                    val split = MapCull.lodSplit(cam, centres)
                    val vis = (0 until 12).map { i -> MapCull.visible(cam, kinds[i % 4], centres[i], 300.0 + 50 * i, i == 5, false, 20000.0) } +
                        listOf(MapCull.visible(cam, "prop", centres[0], 1.0, false, split.near.isEmpty(), 20000.0), MapCull.visible(cam, "prop", centres[0], 1.0, false, split.far.isEmpty(), 20000.0))
                    path.add(listOf(split.near, split.far, vis))
                }
                return@check path
            }
            "ray" -> return@check rayCase()
            "clock" -> return@check listOf(120L to 0L, 120L to 30L, 90L to 0xFFFFFFFFL, 45L to null).map { (frames, loop) ->
                val c = GimmickClock(frames, loop)
                sha256Hex(Json.stringify((0 until 40).map { k -> c.advance(0.016 + (k % 5) * 0.011) }))
            }
        }
        val (st, mission) = id.split('|')
        val stage = MapScene.stages(game).first { it.id == st }
        val sc = MapScene.load(game, stage, mission, true, true)
        val centres = ArrayList<Pair<DoubleArray, Double>>()
        for (m in Arc.parse(Golden.read("nativeWii/rom/stage/$st/$st.arc")).members.filter { it.type == ArcTypes.RMD })
            for (o in Rmd.parse(m.data).objects) centres.add(sphere(o.geometry.pos))
        val v = MapCamera(); v.home(centres.map { it.first })
        fun viewOf(c: MapCamera) = r6(c.view())
        val out = jo("home" to listOf(r6(v.position), v.yaw, v.pitch, viewOf(v)),
            "centres" to sha256Hex(Json.stringify(centres.map { (c, r) -> listOf(r6(c), JsMath.round(r * 1e6) / 1e6) })))
        sc.start?.let { start ->
            val w = MapCamera(); w.toStart(start)
            out["start"] = listOf(r6(w.position), w.yaw, w.pitch, viewOf(w))
            w.move(300.0, -40.0, 1200.0); out["moved"] = r6(w.position)
            w.lookAt(doubleArrayOf(start.pos[0][0].toDouble(), start.pos[0][1].toDouble(), start.pos[0][2].toDouble()), 900.0)
            out["lookAt"] = listOf(r6(w.position), r6(doubleArrayOf(w.yaw, w.pitch)))
        }
        sc.lighting?.let { L ->
            val lights = MapLights(); lights.set(L); lights.updateDirs(v.view())
            out["lights"] = jo("U" to listOf(r6(lights.keyColor), r6(lights.fillColor), r6(lights.ambOverride), r6(lights.fogColor), r6(lights.fogRange), r6(lights.keyDir), r6(lights.fillDir)),
                "O" to listOf(r6(lights.oKeyColor), r6(lights.oFillColor), r6(lights.oAmbOverride), r6(lights.oKeyDir), r6(lights.oFillDir)), "bg" to r6(lights.background))
        }
        out
    }
}
