// Where the game keeps its streamed sounds and what they are, in words a modder knows (port of soundlist.js):
//   voice  sound/stream/voice/<group>/data   3hNNN = the lines of character plNNN (Otomo Sorin, pl029, speaks from 3h041),
//          3sNNN = his extra lines, otomo/3hNNN_004* = as a partner, tenka/3hNNN_ten_* = in Tenka mode
//   music  sound/stream/bgm/data   ·   event  sound/stream/event/data (one mixed track per cutscene)
// The numbers of voice lines mean the same for every character: found by looking which ARCs name them.
package io.github.dezer04.sb3umodstudio.core

object SoundList {
    const val SOUND = "nativeWii/sound/stream/"
    const val MUSIC_DIR = SOUND + "bgm/data"
    const val EVENT_DIR = SOUND + "event/data"
    /** the tables of the songs: these ARCs name every song that can play */
    val MUSIC_TABLES = listOf("nativeWii/rom/jpn/basara.arc", "nativeWii/rom/jpn/gallery/music.arc")
    private val PATH = Regex("^nativeWii/sound/.+\\.dspw$", RegexOption.IGNORE_CASE)
    private val EXT = Regex("\\.dspw$", RegexOption.IGNORE_CASE)
    fun isSoundPath(p: String) = PATH.matches(p)
    /** a table line that only follows a replaced song */
    fun isTableRow(path: String, type: Int) = type == Dspw.STRQ_TYPE && path in MUSIC_TABLES
    private fun leafOf(p: String) = p.substringAfterLast('/').replace(EXT, "")
    fun kindOf(p: String) = if (p.startsWith("$MUSIC_DIR/")) "music" else if (p.startsWith("$EVENT_DIR/")) "event" else if (p.startsWith(SOUND + "voice/")) "voice" else "other"

    private fun mainGroup(pl: String) = "3h" + if (pl == "pl029") "041" else pl.substring(2)
    /** a folder that holds a character's voice; prefix: the files of it that are his */
    class VoiceDir(val dir: String, val prefix: String)
    fun voiceDirs(pl: String): List<VoiceDir> {
        val g = mainGroup(pl); val v = SOUND + "voice/"
        return listOf(VoiceDir("$v$g/data", ""), VoiceDir("${v}3s${pl.substring(2)}/data", ""), VoiceDir(v + "otomo/data", g + "_"), VoiceDir(v + "tenka/data", g + "_"))
    }
    private val OWNER = Regex("^3([hs])(\\d{3})(?:_|$)")
    /** the character a voice file belongs to ('pl001'), or null (soldiers, narrator, officers of the enemy) */
    fun voiceOwner(path: String): String? {
        val m = OWNER.find(leafOf(path)) ?: return null; val (kind, no) = m.destructured; val n = if (kind == "h" && no == "041") 29 else no.toInt()
        return if (n > 29 || (kind == "h" && no == "029")) null else "pl" + n.toString().padStart(3, '0')
    }

    val VOICE_GROUPS = listOf("Pertarungan", "Pilih karakter", "Mode Tenka", "Jadi rekan", "Percakapan", "Cerita tambahan", "Mungkin tidak dipakai game")
    val MUSIC_GROUPS = listOf("Tema karakter", "Menu", "Stage", "Lagu tema", "Cutscene", "Lainnya")
    val EVENT_GROUPS = listOf("Cerita karakter", "Misi cerita", "Pertemuan", "Adegan di stage", "Lainnya")
    val UNUSED = VOICE_GROUPS[6]

    /** voice files that no table of the game names (868 of 12,408), so nothing seems to play them */
    private val UNLISTED = mapOf(
        "3h000" to "000 004 005 008 010 011 012 013 055 058 059 060 062 074 080 083 095 101 102 103 122 123 141 142 143 144 146 287 288 291 292 293 331 541g 556g 558g 635g 761g",
        "3h001" to "000_ed 004 005 008 010 011 012 013 022 050 058 060 061 071 074 080 082 083 101 103 291 292 293 297 310 541g 558g",
        "3h002" to "000 005 008 010 011 012 013 020_ed_up 058 070 074 075 080 261 292 316 338 613g 614g 615g 684g 685g",
        "3h003" to "000 004 005 010 011 012 013 020 050 051 056 080 101 103 122 125 126 147 150g 151g 331 334 340 352 556g",
        "3h004" to "000 004 005 008 010 011 012 013 053 054 057 058 070 074 080 083 091 093 101 102 103 122 123 125 143 152g 556g 737g",
        "3h005" to "000 004 005 010 011 012 013 020 052 058 059 071 092 102 124 143 338 556g 558g",
        "3h006" to "000 004 005 008 010 011 012 013 020 058 059 060 061 074 075 080 083 091 101 102 103 122 123 124 143 144 146 234 281 287 291 292 293 299 300 301 305 309 310 316 317 318 325 326",
        "3h007" to "000 004 005 008 010 011 012 013 020 050 058 059 060 062 070 074 076 082 102 142 260 556g 558g",
        "3h008" to "074 075 080 119 570g",
        "3h009" to "000 004 005 008 010 011 012_ed 013_ed 020 053 054 059 060 061 062 071 074 103 144 158g 260 611g",
        "3h010" to "000 004 005 010 011 012 013 092 093 103 261 300 301 333 342 344 349 613g 614g 733g",
        "3h011" to "000 004 005 008 010 011 012 013 071 080 082 103 122 124 126 143 261 337",
        "3h012" to "000_ed 004_ed 005_ed 008_ed 010_ed 011_ed 012_ed 013_ed 074_ed 080_ed 337_ed 344_ed 345_ed",
        "3h013" to "000 004 005 008 010_ed 011 012_ed 013 018 074 080 082 102_ed 144 260 556g 558g",
        "3h014" to "000 004 005 010 011 012 013 074 119 124 126 127 151g 570g",
        "3h015" to "000 004 005 008 010 011 012_v1 013 050 058 074 082 261",
        "3h016" to "004 010 011 050 052 057g 059 070g 074g 080g 101 103 142 143 144 154g 233 242 254_ed 261 299 300 301 349_ed 354_ed 536g",
        "3h017" to "004 008g 010 011 020 050 060 070g 072g 080g 082g 099 103 156g 287 292 293 356",
        "3h018" to "004 008g 010 011 058 060 070g 077g 080g 082g 100 102 103 141 144 232 260",
        "3h019" to "008g 010 011 050 051 052 059 060_ed 074g 080g 082g 091 102_ed 103 245 260 287 290 292 293_ed 338_ed 339 =VC10_008_ed",
        "3h020" to "004 008g 058 060 070g 072g 080g 260 315 316 317 321 323 325 326 327 335_ed 355 613g 614g",
        "3h021" to "004 008g 050 070g 074g 083g 097 101 103 313 314 324 325 334 339 801g",
        "3h022" to "004 008g 010 011 020 058 062 074g 078g 101 102 103 144 291 299 300 301 308 309 310 318 336 556g 802g",
        "3h023" to "004 008g 010 011 020 052 053 054 060 070g 074g 101 103 143 144 294 299 300",
        "3h024" to "004 008g 050 051 057g 059 070g 074g 080g 082g 101 102 103 142 143 144 291 292 293 310 317 318 334 335_v1 =VC14_008_chohatsu",
        "3h025" to "004 008g 053 058 059 074g 080g 082g 095 101 102 103 142 143 144 291 292 293 350 613g 614g",
        "3h026" to "004 008g 055 058 059 060 062 070g 072g 074g 080g 096 100 142 143 144 301 334",
        "3h027" to "008g 058g 059g 070g 082g 260g 802g",
        "3h028" to "008g 059g 060g 074g 080g 260g 501g",
        "3h037" to "004",
        "3h038" to "004 233 334",
        "3h039" to "004",
        "3h040" to "004",
        "3h041" to "004 038 058g 059g 060g 070g 082g 129g 130g 501ag 556g 558g",
        "3h042" to "004",
        "3h043" to "004 800_1g 800_2g 800_3g 800g 801_1g 801g",
        "3h044" to "500g 501g 502g 506g 507g 508g 525g 526g 527g 528g 529g 530g 531g 532g 533g 534g 535g 536g 537g 538g 539g 540g 541g 542g 543g 544g 547_vg 548_vg 549_vg",
        "3h050" to "051 059 061 063 066_up 067 069 084 117_up 162_up 169 174 203 205 339 340 350 352 357_up 358 362_up 365 366_up 378_up 379 382_up 393 396 408 409 410 414 418 420 421 430 434 435 436 442 825g 840g 877g 878g 879g",
        "3h051" to "036 038 042 048 087 095_up 098_up 109_up 137 138 357 359 364 367 368_up 814g 840g 844g 849g 850g",
        "3h052" to "040 041 142_up 143 333 370_v1 371_v1 372_v1 373_v1 376 377 378 379 380 381 388 389 390 391 394 395 396 397 398 399 400 848g =3n052_852g =3n052_853g =3n052_854g =3n052_855g",
        "3h053" to "041 080_up 095 096 100 101 102 107 341 342 873g 874g 892g 902g 903g 904g 905g 906g 907g 908g 909g 910g 911g 912g 916g 917g 918g 919g 920g 921g 922g 923g 924g 925g 926g 927g 931g 932g 933g 934g 935g 936g 937g 938g",
        "3h054" to "004 056 060 103 122 123 126 128_up 138 330 837g",
        "3h055" to "004_up 101 103 123 124 126 137 138",
        "3h056" to "004_up 062_up 101_up 122_up 123_up 126_up",
        "3h057" to "004 126",
        "3h058" to "004 101 869g 874g",
        "3s000" to "014 275 421",
        "3s001" to "048",
        "3s002" to "343 346",
        "3s003" to "035 051 052 297 370",
        "3s004" to "256 276_v1",
        "3s005" to "053 236 470",
        "3s006" to "013 014 022 027 129 551",
        "3s007" to "189 385_ed 421",
        "3s009" to "136 137 178 413",
        "3s010" to "095 125",
        "3s012" to "188_ed 197_ed",
        "3s013" to "008",
        "3s014" to "191",
        "3s015" to "009",
        "3s022" to "009g 011g 165g",
        "3s023" to "005g 006g 007g 008g 009g 010g 011g 012g",
        "3s028" to "001g 104g 106g 108g 110g 169g 208g",
    )
    private val unlisted = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()
    private fun isUnlisted(folder: String, leaf: String) =
        leaf in unlisted.getOrPut(folder) { (UNLISTED[folder] ?: "").split(' ').filter { it.isNotEmpty() }.mapTo(HashSet()) { if (it[0] == '=') it.substring(1) else "${folder}_$it" } }

    private class Words(val title: String, val group: String, val pl: String? = null)
    private val LINE = Regex("^3([hs])\\d{3}_(\\d{3})(.*)$")
    private fun voiceName(path: String): Words {
        val leaf = leafOf(path); val folder = path.split('/').takeLast(3)[0]; val m = LINE.find(leaf); val n = m?.groupValues?.get(2)?.toInt() ?: -1; val s = m?.groupValues?.get(1) == "s"
        val rest = m?.groupValues?.get(3) ?: ""; val more = if (rest.isNotEmpty() && rest != "g") " " + rest.replaceFirst(Regex("^_"), "").replace('_', ' ') else ""
        var group: String; val word: String
        if (folder == "otomo") { group = "Jadi rekan"; word = group }
        else if (folder == "tenka" || (n in 600..699 && !s)) { group = "Mode Tenka"; word = group }
        else if (s) { group = "Cerita tambahan"; word = "Cerita" }
        else if (n in 1..3 || n == 10 || n == 11 || n == 20 || n == 23 || n in 400..403 || n in 510..513 || n == 520) { group = "Pertarungan"; word = group }
        else if (n in 500..509) { group = "Pilih karakter"; word = group }           // jpn/title.arc: said when the character is picked
        else { group = "Percakapan"; word = group }
        if (isUnlisted(folder, leaf)) group = UNUSED
        return Words(if (m != null) "$word ${m.groupValues[2]}$more" else leaf.replaceFirst(Regex("^\\w+?_(ten)_"), "").replace('_', ' '), group)
    }

    private val PLACE = mapOf(
        "bs100" to "Nanbu", "bs101" to "Utsunomiya", "bs102" to "Amago", "bs103" to "Otomo Sorin", "bs104" to "Anegakoji",
        "bs200" to "Juutekki", "bs201" to "Trio Miyoshi", "bs202" to "Souku", "bs203" to "Babak final", "etc005" to "Game over",
        "etc006" to "Menang", "id000" to "Layar judul dan menu", "id001" to "Mode Tenka", "id002" to "Yuugi", "id003" to "Kessen",
        "id004" to "Stage selesai", "id005" to "Briefing 1", "id006" to "Briefing 2", "id007" to "Briefing 3", "id008" to "Briefing 4",
        "id009" to "Dream Chance", "id010" to "Dream Chance 2", "id014" to "Hasil pertarungan", "st000" to "Kubota", "st001" to "Date",
        "st002" to "Kawanakajima", "st003" to "Kastil Odawara", "st004" to "Kastil Ueda", "st005" to "Mikatagahara", "st006" to "Osaka musim dingin",
        "st007" to "Desa Saika", "st008" to "Itsukushima", "st009" to "Nakatomigawa", "st010" to "Ishigakibaru", "st011" to "Mimikawa",
        "st012" to "Kastil Noshima", "st013" to "Kanegasaki", "st014" to "Honnoji", "st015" to "Tedorigawa", "st016" to "Ujo",
        "st017" to "Hetsugigawa", "st018" to "Kastil Hasedo", "st019" to "Osorezan", "st021" to "Kastil Kaerikumo", "st023" to "Garis pertahanan",
        "st024" to "Sekigahara", "st030" to "Sekigahara 2", "st031" to "Osaka musim panas", "st033" to "Osaka musim dingin A", "st035" to "Matsunaga",
        "st039" to "Setouchi", "st040" to "Souku", "st041" to "Yamazaki", "st042" to "Kyoto", "st043" to "Oshu",
        "st044" to "Osaka", "st045" to "Takeda", "st199" to "Kouro",
    )
    private fun musicName(path: String, charName: (String) -> String): Words {
        val leaf = leafOf(path).replaceFirst(Regex("^bgm_"), ""); val all = leaf.split('_'); val code = all[0]; val rest = all.drop(1); val n = code.drop(2).toIntOrNull() ?: -1; val place = PLACE[code]
        if (leaf.startsWith("theme")) return Words("Lagu tema " + rest.joinToString(" ").uppercase(), "Lagu tema")
        if (leaf.startsWith("ev")) return Words("Musik cutscene $leaf", "Cutscene")
        if (code.startsWith("bs0")) return Words(charName("pl" + code.substring(2)) + if ("short" in rest) " (pendek)" else "", "Tema karakter")
        if (code.startsWith("bs")) return Words(place ?: leaf, "Tema karakter")
        if (leaf == "id010_naoejyou") return Words("Kastil Naoe", "Menu")
        if (code.startsWith("id")) return Words(place ?: leaf, "Menu")
        if (code.startsWith("st")) { val other = if (n > 99) PLACE["st0" + code.drop(3)] else null; return Words(place ?: if (other != null) "$other (versi lain)" else leaf, "Stage") }
        return Words(place ?: leaf, "Lainnya")
    }
    private val EVENT = Regex("^(ev[a-z]|cd)(\\d{3})_?(.*)$")
    private fun eventName(path: String, charName: (String) -> String): Words {
        val leaf = leafOf(path); val (kind, no, rest) = EVENT.find(leaf)?.destructured ?: return Words(leaf, "Lainnya"); val part = rest.replace('_', ' '); val own = no.toInt() < 30
        return when (kind) {
            "evp" -> Words(if (own) "Cerita ${charName("pl$no")} $part" else "Cerita $no $part", "Cerita karakter", if (own) "pl$no" else null)
            "evm" -> Words("Misi $no adegan $part", "Misi cerita")
            "evs" -> Words("Pertemuan $no $part", "Pertemuan")
            "cd" -> Words("Adegan stage $no $part", "Adegan di stage")
            else -> Words(leaf, "Lainnya")
        }
    }
    /** a sound in words. pl: the character a cutscene is about; owner: the one who speaks */
    class Name(val pl: String?, val title: String, val group: String, val kind: String, val file: String, val owner: String?) : JsonValue {
        override fun toJson() = jo("pl" to pl, "title" to title, "group" to group, "kind" to kind, "file" to file, "owner" to owner)
    }
    /** charName("pl001") gives a character's name */
    fun name(path: String, charName: (String) -> String = { it }): Name {
        val kind = kindOf(path); val file = leafOf(path)
        val n = when (kind) { "music" -> musicName(path, charName); "event" -> eventName(path, charName); "voice" -> voiceName(path); else -> Words(file, "Lainnya") }
        return Name(n.pl, n.title, n.group, kind, file, if (kind == "voice") voiceOwner(path) else null)
    }
    /** the same in one line, for the list of changes: "Suara Sanada Yukimura: Pertarungan 001" */
    fun line(path: String, charName: (String) -> String): String {
        val n = name(path, charName)
        return if (n.kind == "music") "Musik: " + n.title else if (n.kind == "event") "Cutscene: " + n.title else if (n.owner != null) "Suara ${charName(n.owner)}: ${n.title}" else "Suara: " + n.file
    }
}
