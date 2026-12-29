// Where the characters a player is making are kept: a folder of the app, one folder for each character with draft.json, the
// pictures as PNG and the own model and weapon as they came (.glb). Written so that a stop in the middle leaves the last
// whole version: files first, draft.json last and in one step.
package io.github.dezer04.sb3umodstudio.core

import java.io.File

class DraftStore(private val dir: File) {
    /** a character in the list. broken: its file can't be read */
    class Entry(val key: String, val name: String, val base: Int, val saved: Long, val broken: Boolean)
    private fun of(key: String): File { require(KEY.matches(key)) { "draft $key" }; return File(dir, key) }
    fun newKey(): String { var k: String; do { k = kotlin.random.Random.nextLong(1L shl 40).toString(36) } while (of(k).exists()); return k }

    fun list(): List<Entry> = (dir.listFiles() ?: emptyArray()).filter { it.isDirectory && KEY.matches(it.name) }.map { f ->
        try { val m = json(f); Entry(f.name, m["name"] as? String ?: "", int(m["base"]) ?: 0, (m["saved"] as? Number)?.toLong() ?: 0, false) } catch (e: Exception) { Entry(f.name, "", 0, f.lastModified(), true) }
    }.sortedByDescending { it.saved }
    fun delete(key: String) { of(key).deleteRecursively() }

    @Suppress("UNCHECKED_CAST")
    private fun json(f: File): Map<String, Any?> {
        val m = Json.parse(File(f, "draft.json").readText()) as Map<String, Any?>; val v = int(m["v"]); val b = int(m["base"])
        require(v != null && v in 1..VERSION && b != null && b in Roster.BASES.indices) { "draft.json" }
        return m
    }
    private fun write(f: File, d: ByteArray) { val t = File(f.parentFile, f.name + ".tmp"); t.outputStream().use { it.write(d); it.fd.sync() }; if (!t.renameTo(f)) { f.delete(); if (!t.renameTo(f)) throw java.io.IOException(f.name) } }

    /** kept by identity: a picture or model that didn't change is not written again */
    private val written = HashMap<String, Any?>()
    @Synchronized fun save(d: Draft) {
        val f = of(d.key); if (!f.isDirectory && !f.mkdirs()) throw java.io.IOException(f.path)
        fun file(name: String, id: Any?, data: () -> ByteArray) {
            val at = File(f, name); val k = d.key + "/" + name
            if (id == null) { at.delete(); written.remove(k); return }
            if (written[k] === id && at.exists()) return
            write(at, data()); written[k] = id
        }
        for ((n, p) in listOf("cg" to d.cg, "face" to d.face, "kamon" to d.kamon)) file("$n.png", p) { Gltf.encodePng(p!!.rgba, p.w, p.h) }
        // an own file that is gone from the disk already: the draft still knows its name
        for ((n, o) in listOf("model" to d.model, "weapon" to d.weapon.own)) if (o == null || o.glb != null) file("$n.glb", o?.glb) { o!!.glb!! }
        write(File(f, "draft.json"), Json.stringify(toJson(d), 1).toByteArray(Charsets.UTF_8))
    }
    /** the whole draft, or null when it can't be read */
    @Synchronized fun load(key: String): Draft? {
        val f = of(key); val m = try { json(f) } catch (e: Exception) { return null }
        fun picture(n: String): Rgba? {
            val at = File(f, "$n.png"); if (!at.exists()) return null; val (w, h) = Roster.SIZES.getValue(n)
            return try { Gltf.decodePng(at.readBytes()).takeIf { it.w == w && it.h == h }?.let { Rgba(it.rgba, w, h) }?.also { written["$key/$n.png"] = it } } catch (e: Exception) { null }
        }
        fun glb(n: String) = File(f, "$n.glb").takeIf { it.exists() }?.readBytes()?.also { written["$key/$n.glb"] = it }
        return fromJson(key, m, ::picture, ::glb)
    }

    companion object {
        const val VERSION = 1
        private val KEY = Regex("[a-z0-9]{1,24}")
        private fun int(v: Any?) = (v as? Number)?.toInt()

        // -------------------------------------------------------------------------------------------- the draft as JSON
        private fun colour(c: PartColour?) = c?.let { jo("on" to it.on, "hue" to it.hue, "sat" to it.sat, "val" to it.v, "keepSkin" to it.keepSkin) }
        private fun tone(c: FxTone?) = c?.let { jo("on" to it.on, "hue" to it.hue, "sat" to it.sat, "val" to it.v, "white" to it.white) }
        private fun own(o: OwnFile?) = o?.let { jo("file" to it.file, "bright" to it.bright, "mode" to if (it.add) "add" else "all") }
        internal fun toJson(d: Draft) = jo("v" to VERSION, "base" to d.base, "costume" to d.costume, "modId" to d.modId, "charId" to d.charId, "version" to d.version, "author" to d.author, "name" to d.name,
            "nameJa" to d.nameJa, "army" to d.army, "colours" to d.colours.mapValues { colour(it.value) }, "model" to own(d.model), "weapon" to jo("colour" to colour(d.weapon.colour), "own" to own(d.weapon.own), "sheath" to d.weapon.sheath),
            "ally" to d.ally, "fx" to d.fx?.let { f -> LinkedHashMap<String, Any?>().also { m -> m["all"] = tone(f.all); f.groups.forEach { (k, v) -> m[k] = tone(v) }; m["from"] = f.from } },
            "moves" to d.moves?.let { jo("skills" to it.skills, "chain" to it.chain, "finish" to it.finish) }, "photo" to d.photo, "faceBox" to jo("x" to d.faceBox.x, "y" to d.faceBox.y, "s" to d.faceBox.s),
            "strength" to jo("health" to d.strength.health, "attack" to d.strength.attack, "defense" to d.strength.defense), "expert" to d.expert?.let { jo("hp" to it.hp, "attack" to it.attack, "defense" to it.defense) },
            "source" to d.source, "mine" to d.mine, "step" to d.step, "saved" to d.saved, "renamed" to d.renamed)
        internal fun fromJson(key: String, m: Map<String, Any?>, picture: (String) -> Rgba?, glb: (String) -> ByteArray?): Draft {
            fun map(v: Any?) = v as? Map<*, *>
            fun num(v: Any?, def: Double) = (v as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: def
            fun str(k: String) = m[k] as? String ?: ""
            fun colour(v: Any?) = map(v)?.let { PartColour(it["on"] == true, num(it["hue"], 0.0), num(it["sat"], 1.0), num(it["val"], 1.0), it["keepSkin"] != false) }
            fun tone(v: Any?) = map(v)?.let { FxTone(it["on"] == true, num(it["hue"], 0.0), num(it["sat"], 1.0), num(it["val"], 1.0), it["white"] != false) }
            fun own(v: Any?, n: String) = map(v)?.let { OwnFile(it["file"] as? String ?: "model.glb", glb(n), it["bright"] == true, it["mode"] == "add") }
            fun some(v: Any?) = (v as? Number)?.toDouble()
            val base = int(m["base"])!!; val w = map(m["weapon"]); val fx = map(m["fx"]); val mv = map(m["moves"]); val box = map(m["faceBox"]); val st = map(m["strength"]); val ex = map(m["expert"]); val def = Draft(key, base)
            fun step(k: String) = (st?.get(k) as? String)?.takeIf { it in CharCore.STEPS_OF } ?: "normal"
            return Draft(key, base, if (int(m["costume"]) == 0) 0 else 1, str("modId"), str("charId"), str("version").ifEmpty { def.version }, str("author"), str("name"), str("nameJa"), str("army"),
                map(m["colours"])?.entries?.mapNotNull { (k, v) -> colour(v)?.let { k.toString() to it } }?.toMap(LinkedHashMap()) ?: emptyMap(), own(m["model"], "model"), WeaponChoice(colour(w?.get("colour")), own(w?.get("own"), "weapon"), w?.get("sheath") == true),
                int(m["ally"])?.takeIf { it in CharCore.ALLIES } ?: -1,
                fx?.let { f -> CharFx.read(FxChoice(tone(f["all"]), CharFx.GROUPS.mapNotNull { g -> tone(f[g])?.let { g to it } }.toMap(), map(f["from"])?.entries?.mapNotNull { (k, v) -> int(v)?.let { k.toString() to it } }?.toMap() ?: emptyMap())) },
                if (mv != null && Moves.canMix(base)) Moves.read(MoveSet(map(mv["skills"])?.entries?.associate { (k, v) -> k.toString() to ((v as? List<*>)?.map { it.toString() } ?: emptyList()) } ?: emptyMap(), int(mv["chain"]) ?: 0, mv["finish"] as? String), base) else null,
                picture("cg"), picture("face"), picture("kamon"), m["photo"] == true, if (box != null) FaceBox(num(box["x"], 176.0), num(box["y"], 56.0), num(box["s"], 160.0)) else FaceBox(),
                Strength(step("health"), step("attack"), step("defense")), if (ex != null) Expert(some(ex["hp"]), some(ex["attack"]), some(ex["defense"])) else null,
                str("source"), m["mine"] == true, str("step").ifEmpty { "base" }, (m["saved"] as? Number)?.toLong() ?: 0, m["renamed"] == true)
        }
    }
}
