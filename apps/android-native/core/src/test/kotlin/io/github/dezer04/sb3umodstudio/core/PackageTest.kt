package io.github.dezer04.sb3umodstudio.core

import org.junit.Test
import java.io.File

class PackageTest {
    private val arcs = HashMap<String, Arc>()
    private fun arc(p: String) = arcs.getOrPut(p) { Arc.parse(Golden.read(p)) }

    @Test fun dolphin() {
        val seen = HashMap<String, Int>()
        Golden.check("dolphin") { id ->
            if (id.startsWith("xxh:")) {
                val n = id.substring(4).toInt()
                return@check jo("h" to java.lang.Long.toHexString(Dolphin.xxh64(Golden.synth("random", n, 77L + n))).padStart(16, '0'))
            }
            val (p, name) = id.split('|')
            val a = arc(p); val m = a.get(name, ArcTypes.TEX)!!; val pd = a.get(name, ArcTypes.PLT)?.data
            val out = jo("name" to Dolphin.name(m.data, pd), "flat" to Dolphin.name(m.data, pd, false), "mip" to Dolphin.mipSampling(a, name, "/$p"))
            val k = seen.getOrDefault(p, 0); seen[p] = k + 1
            if (k < 2) { val r = Tex.rgba(m.data, pd); out["chain"] = Dolphin.mipChain(r.rgba, r.w, r.h, 4).map { listOf(it.w, it.h, Golden.sha(it.rgba)) } }
            out
        }
    }

    private fun mutate(src: ByteArray, seed: Long): ByteArray {
        val a = src.toMutableList()
        var i = 0
        while (i < a.size) { a[i] = (a[i].toInt() xor 0x55).toByte(); i += 997 }
        a.addAll(a.size shr 1, Golden.synth("text", 100, seed).toList())
        val at = a.size shr 2; val del = minOf(50, a.size shr 3)
        repeat(del) { a.removeAt(at) }
        return a.toByteArray()
    }

    @Test fun vcdiff() = Golden.check("vcdiff") { id ->
        val (src, dst) = when {
            id.startsWith("member:") -> {
                val members = arc("nativeWii/rom/player/pl008/pl008_model.arc").members
                val i = members.indexOfFirst { it.key == id.substring(7) }
                members[i].data.let { it to mutate(it, 11L + i) }
            }
            id == "empty-source" -> ByteArray(0) to Golden.synth("text", 5000, 5)
            id == "same" -> Golden.synth("random", 3000, 9) to Golden.synth("random", 3000, 9)
            else -> {
                val big = Golden.synth("runs", 9 shl 20, 3)
                big.copyOf(5 shl 20) to (mutate(big.copyOf(1 shl 20), 4) + big.copyOfRange(1 shl 20, big.size))
            }
        }
        val v = Vcdiff.encode(src, dst); val back = Vcdiff.decode(src, v, dst.size)
        jo("len" to v.size, "sha" to Golden.sha(v), "ok" to back.contentEquals(dst), "dst" to Golden.sha(dst))
    }

    @Test fun weapons() = Golden.check("weapons") { id ->
        val (pl, a, b) = id.split('|')
        fun P(n: String) = "nativeWii/rom/player/$pl/${pl}_$n.arc"
        if (a == "plan") {
            val body = Rmd.parse(arc(P("model")).members.first { it.type == ArcTypes.RMD }.data)
            val models = arc(P(b)).members.filter { it.type == ArcTypes.RMD }.map { Weapons.WeaponModel(it.name, Rmd.parse(it.data)) }
            val (plan, skipped) = Weapons.weaponPlan(body, models)
            return@check jo("plan" to plan.map { listOf(it.m.name, it.attach, it.where) }, "skipped" to skipped.map { listOf(it.m.name, it.why) })
        }
        val r = Weapons.planSwap(pl, Arc.parse(Golden.read(P(a))), Arc.parse(Golden.read(P(b))), P(a), P(b), arc(P("def")))
        jo("arc" to r.arc?.let { Golden.sha(it.build()) }, "mapping" to r.mapping.map { listOf(it.first, it.second) }, "warnings" to r.warnings, "errors" to r.errors)
    }

    @Test fun texindex() = Golden.check("texindex") { id ->
        @Suppress("UNCHECKED_CAST")
        val paths = (Json.parse(Golden.cases("texindex").first { it.id == "index" }.json.ifEmpty { "{}" }) as Map<String, Any?>)["paths"] as? List<String>
            ?: listOf("nativeWii/rom/player/pl008", "nativeWii/rom/stage/st001", "nativeWii/rom/jpn/common", "nativeWii/rom/enemy").flatMap { d ->
                Golden.list(d).filter { it.endsWith(".arc") }.map { "$d/$it" } }
        val tables = LinkedHashMap<String, List<HeadRow>>()
        for (p in paths) tables[p] = Arc.headRows(Golden.read(p))
        val idx = TexIndex.fromTables(paths.sorted(), tables)
        when (id) {
            "index" -> jo("paths" to paths, "arcs" to idx.arcs, "names" to sha256Hex(Json.stringify(idx.names)), "rows" to Golden.sha(LE.u32(idx.rows)), "count" to idx.count)
            "categories" -> jo("cats" to sha256Hex(Json.stringify(idx.names.map { listOf(TexIndex.categoryOf(it), TexIndex.groupOf(it)) })),
                "sample" to idx.names.take(40).map { listOf(it, TexIndex.categoryOf(it), TexIndex.groupOf(it)) })
            else -> (paths + listOf("nativeWii/rom/battle.arc", "nativeWii/sound/x.brsar", "nativeWii")).map { TexIndex.folderOf(it) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun sb3umod() = Golden.check("sb3umod") { id ->
        if (id.startsWith("precheck:")) {
            fun P(id: String, vararg o: Pair<String, Any?>) = Sb3umod.Package(linkedMapOf<String, Any?>("id" to id, "name" to "Mod $id").also { it.putAll(o) }, emptyMap(), "")
            val scen = listOf(
                listOf(P("a"), P("b", "conflicts" to listOf("a")), P("c", "requires" to listOf("a")), P("d", "requires" to listOf("zz"))) to "jp",
                listOf(P("x", "bases" to jo("any" to false, "tested" to listOf("id@1.4.1"))), P("y", "requires" to listOf("x")), P("z", "conflicts" to listOf("q")), P("q")) to "id@1.4.1",
                listOf(P("x", "bases" to jo("any" to false, "tested" to listOf("id"))), P("y", "requires" to listOf("w")), P("w")) to "jp",
            )
            val (pk, base) = scen[id.substring(9).toInt()]
            return@check Sb3umod.precheck(pk, base)
        }
        val golden = Json.parse(Golden.cases("sb3umod").first { it.id == id }.json) as Map<String, Any?>
        val candidates = golden["candidates"] as List<String>
        val tz = (golden["tz"] as Double).toInt()
        val zone = java.time.ZoneOffset.ofTotalSeconds(-tz * 60)
        val game = FolderGame(Golden.root!!, true)
        val heads = LinkedHashMap<String, List<HeadRow>>()
        for (p in candidates) heads[p] = Arc.headRows(game.read(p)!!)
        val edits = LinkedHashMap<String, Arc>()
        val mp = "nativeWii/rom/player/pl008/pl008_model.arc"; val model = Arc.parse(game.read(mp)!!)
        val tex = model.members.first { it.type == ArcTypes.TEX }; val r = Tex.rgba(tex.data)
        val inv = r.rgba.copyOf(); var i = 0
        while (i < inv.size) { inv[i] = (255 - inv.u8(i)).toByte(); inv[i + 1] = (255 - inv.u8(i + 1)).toByte(); i += 4 }
        tex.setData(Tex.retexture(tex.data, inv, r.w, r.h))
        val rmd = model.members.first { it.type == ArcTypes.RMD }; val w = Rmd.parseWrapper(rmd.data)
        val newTex = w.texPaths[0] + "_golden"
        rmd.setData(Rmd.setTexPaths(rmd.data, listOf(newTex) + w.texPaths.drop(1)))
        model.members.add(Member(newTex, ArcTypes.TEX, tex.flags, data = tex.data))
        edits[mp] = model
        val wp = "nativeWii/rom/player/pl008/pl008_wep01.arc"; val wep = Arc.parse(game.read(wp)!!)
        wep.members.removeAt(wep.members.size - 1)
        edits[wp] = wep
        val meta = jo("id" to "golden-test", "name" to "Golden test", "version" to "1.0", "author" to "test", "description" to "uji ñ ✓", "license" to "CC BY 4.0",
            "app_min" to "1.0.8.1", "bases" to jo("any" to true, "tested" to listOf("jp")))
        val extra = linkedMapOf("preview.jpg" to Golden.synth("random", 2000, 21), "textures/tex1_64x64_0123456789abcdef_14.png" to Golden.synth("random", 500, 22))
        val built = Sb3umod.buildPackage(meta, edits, game, heads = { heads }, extra = extra, zone = zone)
        val pkg = Sb3umod.readPackage(built.bytes)
        val applied = Sb3umod.applyPackages(game, listOf(pkg))
        jo("candidates" to candidates, "bytes" to Golden.sha(built.bytes), "len" to built.bytes.size, "manifest" to built.manifest, "copies" to built.copies,
            "read" to pkg.sha256, "applied" to jo("files" to applied.files.map { (p, d) -> listOf(p, Golden.sha(d)) }, "create" to applied.create,
                "refused" to applied.refused.map { listOf(it.first, it.second) }, "kept" to applied.kept),
            "riiv" to Golden.sha(Sb3umod.riivolutionZip(applied.files, applied.create, zone)), "tz" to tz)
    }
}
