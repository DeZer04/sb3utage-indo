package io.github.dezer04.sb3umodstudio.core

import org.junit.Test

/** Motion documents (written back, old codes repaired) and character effects against the web's (golden "lmtdoc", "fx"). */
class FxLmtDocTest {
    /** golden/make_golden.mjs oldCodes() */
    private fun oldCodes(src: ByteArray, doc: LmtFile): ByteArray? {
        val d = src.copyOf(); var hit = 0
        for (i in 0 until d.be16(6)) {
            val o = d.s32(8 + 4 * i)
            if (o == 0 || doc.slots[i] == null) continue
            val t = d.s32(o); val tc = d.s32(o + 4)
            for (k in 0 until tc step 2) {
                val a = t + 0x24 * k; val type = d.u8(a + 3); val size = d.s32(a + 8); val off = d.s32(a + 12)
                if (size == 0) continue
                when (type) {
                    4 -> { d[off] = 0; d[off + 1] = (k % 8).toByte(); hit++ }
                    5 -> { d[off] = (k % 8).toByte(); hit++ }
                    7 -> { d[off] = (d.u8(off) and 0xF0).toByte(); d[off + 1] = ((d.u8(off + 1) and 0x1F) or 0x40).toByte(); hit++ }
                }
            }
        }
        return if (hit > 0) d else null
    }

    @Test fun motions() = Golden.check("lmtdoc") { id ->
        val (p, name) = id.split('|')
        val m = Arc.parse(Golden.read(p)).get(name, ArcTypes.LMT)!!
        val doc = LmtDoc.read(m.data); val r0 = LmtDoc.repair(m.data); val r = oldCodes(m.data, doc)?.let { LmtDoc.repair(it) }
        jo("same" to LmtDoc.write(doc).contentEquals(m.data), "motions" to doc.slots.map { q -> q?.let { listOf(it.frames, it.loop, it.tracks.size, it.groups.map { g -> g.events.size }) } },
            "clean" to listOf(r0.tracks, r0.motions), "repair" to r?.let { listOf(it.tracks, it.motions, it.bytes?.let { b -> Golden.sha(b) }) })
    }

    @Test fun effects() {
        val shared by lazy { Arc.parse(Golden.read("nativeWii/rom/battle.arc")).members.mapTo(HashSet()) { it.name } }
        Golden.check("fx") { p ->
            val pl = p.split('/')[3]; val arc = Arc.parse(Golden.read(p))
            val motions = arc.members.filter { it.type == ArcTypes.LMT }.map { Fx.Motions(LmtDoc.read(it.data), null) }
            val broken = Arc.parse(Golden.read(p)); broken.members.removeAt(broken.members.indexOfFirst { it.type == ArcTypes.EFL })
            broken.members.firstOrNull { it.type == ArcTypes.TEX && it.name.startsWith("effect") }?.let { broken.members.remove(it) }
            jo("eco" to Fx.readEco(Fx.ecoOf(arc, pl)!!.data).map { listOf(it.kind, it.path) },
                "mef" to Fx.readMef(Fx.mefOf(arc, pl)!!.data).map { listOf(it.coll, it.slot, it.joint, it.mask, it.next) },
                "efl" to arc.members.filter { it.type == ArcTypes.EFL }.map { m -> val E = Fx.readEfl(m.data); listOf(m.name, E.size, E.els.map { e -> listOf(e.type, e.com, e.comSize, e.body, e.bodySize, e.mask, e.assets, e.tex, e.ean, e.model) }) },
                "ean" to arc.members.filter { it.type == ArcTypes.EAN }.map { Fx.readEan(it.data) },
                "events" to motions.map { q -> q.doc.slots.map { m -> m?.let { Fx.effectEvents(it).map { e -> listOf(e.frame, e.bit, e.rec, e.len) } } } },
                "check" to Fx.check(pl, arc, shared, motions, arc), "checkNoOrig" to Fx.check(pl, arc, shared, motions), "broken" to Fx.check(pl, broken, shared, orig = arc))
        }
    }

    /** a changed list of effects with new effect files: they go into every copy of the list, at the right place */
    @Test fun effectsInCopies() = Golden.check("fxcopy") { id ->
        val p = "nativeWii/rom/player/pl000/pl000_def.arc"; val arc = Arc.parse(Golden.read(p))
        if (id == "swap") {
            // another character's effect with models of its own in place of one that the character as an opponent has too
            val src = Arc.parse(Golden.read("nativeWii/rom/player/pl015/pl015_def.arc")); val x = src.get("effect\\efl\\pl\\pl015\\pl015_300", ArcTypes.EFL)!!
            FxEdit.insert(arc, FxEdit.assetsFor(x.data, src)); arc.get("effect\\efl\\pl\\pl000\\pl000_000", ArcTypes.EFL)!!.setData(x.data.copyOf())
        } else {
            val eco = Fx.ecoOf(arc, "pl000")!!; val efl = arc.members.first { it.type == ArcTypes.EFL }; val i = arc.members.indexOf(efl)
            val list = eco.data.copyOf(); list[list.size - 1] = (list[list.size - 1].toInt() xor 1).toByte(); eco.setData(list)
            arc.members.add(i, Member("effect\\img\\zz_uji_BM", ArcTypes.TEX, efl.flags, data = ByteArray(200) { 7 }))
            arc.members.add(arc.members.indexOf(eco), Member("effect\\efl\\zz_uji", ArcTypes.EFL, efl.flags, data = efl.data.copyOf()))
        }
        @Suppress("UNCHECKED_CAST") val cand = (Json.parse(Golden.cases("fxcopy").first().json) as Map<String, Any?>)["candidates"] as List<String>
        val game = FolderGame(Golden.root!!, true); val heads = LinkedHashMap<String, List<HeadRow>>(); for (q in cand) heads[q] = Arc.headRows(game.read(q)!!)
        val meta = jo("id" to "efek-uji", "name" to "Efek uji", "version" to "1.0", "author" to "uji", "description" to "", "bases" to jo("any" to true, "tested" to listOf("jp")))
        val built = Sb3umod.buildPackage(meta, linkedMapOf(p to arc), game, heads = { heads })
        val done = Sb3umod.applyPackages(game, listOf(Sb3umod.readPackage(built.bytes)))
        org.junit.Assert.assertTrue("a copy got the new files", built.copies.any { " + " in it })
        jo("candidates" to cand, "copies" to built.copies, "manifest" to built.manifest, "bytes" to Golden.sha(built.bytes), "files" to done.files.map { (q, d) -> listOf(q, Golden.sha(d)) },
            "refused" to done.refused.map { listOf(it.first, it.second) })
    }

    /** "Buka paket" with a mod whose motions an old Mod Studio wrote: they are in the studio repaired, and it says so */
    @Test fun openingRepairsOldMotions() {
        org.junit.Assume.assumeTrue(Golden.root != null)
        val p = "nativeWii/rom/player/pl008/pl008_def.arc"; val s = io.github.dezer04.sb3umodstudio.core.studio.Studio(FolderGame(Golden.root!!, original0 = true))
        val arc = Arc.parse(Golden.read(p)); val m = arc.members.first { it.type == ArcTypes.LMT }; val old = oldCodes(m.data, LmtDoc.read(m.data))!!
        m.setData(old)
        val meta = jo("id" to "gerak-lama", "name" to "Gerak lama", "version" to "1.0", "author" to "uji", "description" to "", "bases" to jo("any" to true, "tested" to listOf("jp")))
        val o = io.github.dezer04.sb3umodstudio.core.studio.ModPackage.open(s, Sb3umod.buildPackage(meta, linkedMapOf(p to arc), s.game, copies = false).bytes)
        val want = LmtDoc.repair(old); val now = s.getArc(p).members.first { it.type == ArcTypes.LMT }.data
        org.junit.Assert.assertArrayEquals(want.bytes, now)
        org.junit.Assert.assertEquals("nothing left to repair", 0, LmtDoc.repair(now).motions)
        org.junit.Assert.assertEquals(listOf("${m.short} (${want.motions} gerak)"), o.repaired)
        org.junit.Assert.assertEquals("Paket Gerak lama 1.0 dibuka: 1 file. Gerakan dari Mod Studio lama diperbaiki (1 file); ekspor lagi.", o.toast)
    }
}
