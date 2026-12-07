package io.github.dezer04.sb3umodstudio.core

import org.junit.Test

class MapTest {
    private val game by lazy { FolderGame(Golden.root!!, true) }

    private fun geo(m: RmdModel) = sha256Hex(Json.stringify(m.objects.map { o -> listOf(o.name, o.index, Golden.sha(o.geometry.pos), Golden.sha(o.geometry.nrm)) })) +
        ":" + m.materials.joinToString(",") { it.index.toString() } + ":" + m.draws.joinToString(",") { "${it.mat}/${it.obj}" }
    private fun flat(ms: List<DoubleArray>) = Golden.sha(ms.flatMap { it.toList() }.toDoubleArray())
    private fun tex(t: Map<String, TexRef>) = t.map { (nm, r) -> listOf(nm, r.full, r.arcPath, r.level.w, r.level.h, r.level.off, r.fmt, r.plt != null) }

    @Test fun scenes() = Golden.check("map") { id ->
        val (st, mission, touchS) = id.split('|')
        val touch = touchS == "true"
        val stage = MapScene.stages(game).first { it.id == st }
        val sc = MapScene.load(game, stage, mission, true, touch)
        val maxTex = if (touch) 256 else 512
        val textures = ArrayList<Any?>()
        val out = LinkedHashMap<String, Any?>()
        out["arcs"] = null
        out["maps"] = sc.maps.map { (m, model) -> if (textures.size < 1) textures.add(tex(sc.texturesOf(model, m.name, maxTex))); listOf(m.short, model.objects.size) }
        out["skies"] = sc.skies.map { it.short }
        out["props"] = sc.props.map { p ->
            if (textures.size < 2) textures.add(tex(sc.texturesOf(p.model, p.rmd.m.name, maxTex)))
            listOf(p.name, p.rmd.m.name, p.rmd.path, p.placements.size, flat(p.mats), p.anim?.let { listOf(it.lmt, it.index, it.motion.frames, it.motion.tracks.size) }, p.lod?.m?.name)
        }
        out["soldiers"] = sc.soldiers.map { g ->
            val model = g.model!!.model
            if (textures.size < 3) textures.add(tex(sc.texturesOf(model, g.mem.name, maxTex)))
            listOf(g.mem.name, g.wep?.name, g.mats.size, flat(g.mats), g.spawns.joinToString(",") { it.emId.toString() }, g.farMem?.name, geo(model), g.far?.let { geo(it.model) }, model.wrapper.texPaths)
        }
        out["officers"] = if (sc.officers.isEmpty()) null else listOf(sc.officers.size, flat(sc.officers.map { it.m }), sc.officers.joinToString(",") { it.sp.emId.toString() })
        out["textures"] = textures
        sc.enemyModels?.let { m ->
            out["models"] = listOf(m.byId.map { (k, l) -> listOf(k, l.map { v -> listOf(v.key, v.member?.name, v.lod?.name) }) }, m.officers.map { it.name }, m.weapons.keys.toList(), m.motions.keys.toList())
        }
        out["missions"] = stage.missions
        out["missing"] = sc.missing; out["moving"] = sc.moving; out["lodded"] = sc.lodded; out["noModel"] = sc.noModel; out["capped"] = sc.capped
        out["spawns"] = sc.enemyModels?.let {
            val ma = sc.arcs.first { a -> a.path.endsWith("$mission.arc") }
            sha256Hex(Json.stringify(MapData.missionSpawns(ma.arc).map { sp -> listOf(sp.emId, sp.num, sp.pos, sp.angY, sp.ofs, sp.army, sp.weapon, sp.costume, sp.from, sp.ring, MapData.armyName(sp.army)) }))
        }
        out["lighting"] = sc.lighting?.let { jo("scene" to it.scene, "obj" to it.obj, "fog" to it.fog) }
        out["start"] = sc.start?.let { jo("pos" to it.pos, "angY" to it.angY) }
        out["arcs"] = sc.arcs.map { it.path }
        out
    }
}
