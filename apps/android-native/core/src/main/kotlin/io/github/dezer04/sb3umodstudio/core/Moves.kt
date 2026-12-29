// The moves of a made character ("Jurus"; port of moves.js, which explains how the engine plays them): which of the
// general's own skills lies on which button, a second and third skill when the button is pressed again, how long the square
// combo is and which skill ends it. It comes out as the character's moveset.toml, which holds numbers only.
package io.github.dezer04.sb3umodstudio.core

/** a choice of moves: the skills of each button in the order they are pressed, blows of the square combo, the skill that ends it */
data class MoveSet(val skills: Map<String, List<String>>, val chain: Int, val finish: String?)

object Moves {
    class Button(val key: String, val row: Int, val cmd: Int, val name: String)
    /** the buttons of the four skills, by the game's own short names: the row and the tree button have the same number */
    val BUTTONS: Map<String, Button> = listOf(Button("b", 1, 0x10, "\u25B3"), Button("bb", 2, 0x4000, "L1 + \u25B3"), Button("lb", 3, 0x800, "Stik + \u25B3"),
        Button("ab", 4, 0x200, "\u25A1 + \u25B3")).associateByTo(LinkedHashMap()) { it.key }
    val SKILLS: List<String> = BUTTONS.keys.toList()

    /** what a general's class has, by skill in the order of SKILLS (the fields are explained at MOVES in moves.js) */
    class Gen(val chain: Int, action: IntArray, lv: List<IntArray>, val free: IntArray, val more: Map<String, List<IntArray>> = emptyMap(), val square: Int = 0,
              val stay: List<String> = emptyList(), val combo: Boolean = true) {
        val action: Map<String, Int> = SKILLS.indices.associate { SKILLS[it] to action[it] }
        val lv: Map<String, IntArray> = SKILLS.indices.associate { SKILLS[it] to lv[it] }
    }
    val GENS: Map<Int, Gen> = mapOf(
        0 to Gen(8, intArrayOf(23, 31, 20, 30), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 25, 35), intArrayOf(0, 0, 0), intArrayOf(5, 0, 0)), intArrayOf(58, 57, 56, 55, 54), more = mapOf("b" to listOf(intArrayOf(24, 2, 8), intArrayOf(25, 2, 8), intArrayOf(26, 2, 8), intArrayOf(27, 2, 8), intArrayOf(28, 2, 8)))),
        1 to Gen(8, intArrayOf(26, 15, 14, 16), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 25, 0)), intArrayOf(58, 57, 56, 55, 54), square = -1),
        2 to Gen(8, intArrayOf(11, 12, 10, 13), listOf(intArrayOf(0, 0, 0), intArrayOf(15, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 25, 50)), intArrayOf(58, 57, 56, 55, 54)),
        3 to Gen(8, intArrayOf(24, 21, 22, 20), listOf(intArrayOf(0, 25, 55), intArrayOf(15, 30, 45), intArrayOf(0, 0, 0), intArrayOf(5, 20, 35)), intArrayOf(58, 57, 56, 55, 54, 53, 52), more = mapOf("b" to listOf(intArrayOf(28, 0, 0)), "lb" to listOf(intArrayOf(23, 0, 8))), stay = listOf("b")),
        4 to Gen(8, intArrayOf(10, 12, 11, 13), listOf(intArrayOf(0, 10, 45), intArrayOf(15, 40, 55), intArrayOf(0, 25, 45), intArrayOf(5, 30, 55)), intArrayOf(58, 57, 56, 55, 54), square = -1),
        5 to Gen(8, intArrayOf(20, 23, 21, 22), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 25, 40), intArrayOf(0, 0, 0), intArrayOf(5, 0, 0)), intArrayOf(58, 57, 56, 55, 54)),
        7 to Gen(6, intArrayOf(20, 23, 21, 22), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 0, 0)), intArrayOf(58, 57, 56, 55, 54)),
        9 to Gen(8, intArrayOf(21, 20, 13, 14), listOf(intArrayOf(0, 15, 25), intArrayOf(10, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 30, 40)), intArrayOf(58, 57, 56, 55, 54, 53, 52), more = mapOf("b" to listOf(intArrayOf(22, 2, 0), intArrayOf(23, 3, 0)))),
        10 to Gen(8, intArrayOf(21, 22, 20, 23), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 0, 0)), intArrayOf(58, 57, 56, 55, 54)),
        11 to Gen(8, intArrayOf(25, 26, 20, 27), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 0, 0)), intArrayOf(58, 57, 56, 55, 54), more = mapOf("lb" to listOf(intArrayOf(21, 0, 8), intArrayOf(22, 0, 8), intArrayOf(23, 0, 8)))),
        13 to Gen(8, intArrayOf(11, 21, 10, 20), listOf(intArrayOf(0, 15, 35), intArrayOf(10, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 25, 45)), intArrayOf(58, 57, 56, 55, 54)),
        16 to Gen(8, intArrayOf(10, 25, 15, 30), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 0, 0)), intArrayOf(58, 57, 56, 55, 54)),
        17 to Gen(6, intArrayOf(20, 27, 22, 25), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 15, 30)), intArrayOf(58, 57, 56, 44, 43), combo = false),
        18 to Gen(8, intArrayOf(27, 20, 22, 25), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 25, 40)), intArrayOf(58, 57, 56, 55, 54)),
        19 to Gen(8, intArrayOf(25, 15, 20, 23), listOf(intArrayOf(0, 15, 35), intArrayOf(10, 25, 60), intArrayOf(0, 0, 0), intArrayOf(5, 0, 0)), intArrayOf(58, 57, 56, 55, 54)),
        20 to Gen(8, intArrayOf(35, 20, 25, 30), listOf(intArrayOf(0, 15, 40), intArrayOf(10, 30, 45), intArrayOf(0, 25, 55), intArrayOf(5, 0, 0)), intArrayOf(58, 57, 56, 55, 54, 53, 52), more = mapOf("lb" to listOf(intArrayOf(26, 2, 0), intArrayOf(27, 3, 0)))),
        21 to Gen(8, intArrayOf(15, 27, 20, 25), listOf(intArrayOf(0, 15, 40), intArrayOf(10, 35, 60), intArrayOf(0, 25, 50), intArrayOf(5, 30, 55)), intArrayOf(58, 57, 56, 55, 54)),
        22 to Gen(8, intArrayOf(20, 22, 25, 28), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 0, 0), intArrayOf(0, 15, 35), intArrayOf(5, 25, 45)), intArrayOf(58, 57, 56, 55, 54), more = mapOf("lb" to listOf(intArrayOf(26, 2, 8), intArrayOf(27, 3, 8)))),
        23 to Gen(8, intArrayOf(15, 30, 18, 20), listOf(intArrayOf(0, 10, 0), intArrayOf(10, 25, 0), intArrayOf(0, 5, 0), intArrayOf(5, 15, 0)), intArrayOf(58, 57, 56, 55, 54)),
        24 to Gen(8, intArrayOf(20, 35, 25, 30), listOf(intArrayOf(0, 5, 35), intArrayOf(10, 15, 40), intArrayOf(0, 20, 30), intArrayOf(5, 10, 50)), intArrayOf(58, 57, 56, 55, 54, 53, 52), more = mapOf("lb" to listOf(intArrayOf(26, 2, 0), intArrayOf(27, 3, 0)))),
        25 to Gen(8, intArrayOf(22, 20, 25, 30), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 35, 55), intArrayOf(0, 15, 0), intArrayOf(5, 30, 50)), intArrayOf(58, 57, 56, 55, 54)),
        26 to Gen(6, intArrayOf(20, 35, 25, 30), listOf(intArrayOf(0, 15, 40), intArrayOf(10, 25, 35), intArrayOf(0, 0, 0), intArrayOf(5, 0, 0)), intArrayOf(58, 57, 56, 55, 54, 53, 52), more = mapOf("lb" to listOf(intArrayOf(26, 0, 0), intArrayOf(27, 0, 0)))),
        27 to Gen(8, intArrayOf(20, 27, 22, 25), listOf(intArrayOf(0, 25, 0), intArrayOf(10, 40, 0), intArrayOf(0, 30, 0), intArrayOf(5, 35, 0)), intArrayOf(58, 57, 56, 55, 54)),
        28 to Gen(8, intArrayOf(20, 27, 22, 25), listOf(intArrayOf(0, 15, 0), intArrayOf(10, 0, 0), intArrayOf(0, 0, 0), intArrayOf(5, 25, 40)), intArrayOf(58, 57, 56, 55, 54)),
        29 to Gen(6, intArrayOf(20, 27, 22, 25), listOf(intArrayOf(0, 0, 0), intArrayOf(10, 0, 0), intArrayOf(0, 25, 45), intArrayOf(5, 0, 0)), intArrayOf(58, 57, 56, 55, 54), combo = false),
    )
    /** skills one after the other on one button */
    const val MOST = 3
    fun canMix(base: Int) = base in GENS
    /** can the square combo have another length and end? */
    fun canCombo(base: Int) = GENS[base]?.combo == true
    /** may skill x lie on button k after the skills `before` (k null: at the end of the square combo)? Each comes once: pressing on starts the row again */
    fun mayLie(base: Int, x: String, k: String?, before: List<String> = emptyList()): Boolean {
        val s = GENS[base]?.stay ?: emptyList()
        return x !in before && before.none { it in s } && (x !in s || (x == k && before.isEmpty()))
    }
    /** what can be chosen for button k (null: the end of the square combo) with the skills `list` on it: one list for each press, the next empty one included */
    fun offers(base: Int, k: String?, list: List<String> = emptyList()): List<List<String>> {
        val n = if (k != null) minOf(MOST, list.size + 1) else 1
        return List(n) { i -> SKILLS.filter { mayLie(base, it, k, list.take(i)) } }.filter { it.isNotEmpty() }
    }
    /** the general's own moves: nothing is mixed */
    fun plain(base: Int) = MoveSet(SKILLS.associateWith { listOf(it) }, GENS[base]?.chain ?: 0, null)
    /** a stored choice -> a whole one that can be written; what can't be is the general's own again */
    fun read(m: MoveSet?, base: Int): MoveSet {
        val p = plain(base); val g = GENS[base] ?: return p
        if (m == null) return p
        val skills = LinkedHashMap(p.skills)
        for (k in SKILLS) { val l = m.skills[k] ?: continue; if (l.size in 1..MOST && l.withIndex().all { (i, x) -> x in SKILLS && mayLie(base, x, k, l.take(i)) }) skills[k] = l.toList() }
        if (!g.combo) return p.copy(skills = skills)
        return MoveSet(skills, if (m.chain in 1..g.chain) m.chain else p.chain, m.finish?.takeIf { it in SKILLS && mayLie(base, it, null) })
    }
    fun samePlain(m: MoveSet?, base: Int) = read(m, base) == plain(base)

    private fun hex(n: Int) = "0x" + Integer.toHexString(n).uppercase()
    // entries: [action, level of the skill it needs, command]. cond: only the square row's is written, a skill's is the engine's own -1
    private fun row(n: Int, lv: IntArray, entries: List<IntArray>, cond: Int = 0) = "[[row]]\nrow = $n\nbutton = $n\n${if (n != 0) "" else "cond = $cond\n"}lv = [${lv.joinToString(", ")}]\n" +
        "entries = [${entries.joinToString(", ") { "[${it[0]}, ${it[1]}, ${hex(it[2])}]" }}]\n"
    // how far a button's skill can be learned (1 to 3): a step after a skill may not ask for more on its new button, or it never comes
    private fun most(l: IntArray) = if (l[2] >= l[0] && l[2] >= l[1]) 3 else if (l[1] >= l[0]) 2 else 1
    /** on: the button it lies on */
    private fun moreOf(g: Gen, k: String, on: String) = (g.more[k] ?: emptyList()).map { intArrayOf(it[0], minOf(it[1], most(g.lv.getValue(on))), if (it[2] != 0) it[2] else BUTTONS.getValue(on).cmd) }
    /** the skills that go on when \u25A1 or their button is pressed after them, as long as they lie alone on a button */
    fun goesOn(base: Int): List<String> = GENS[base]?.more?.keys?.toList() ?: emptyList()

    /** the character's moveset.toml, or null when there is nothing to say (the game then plays the general as he is) */
    fun write(base: Int, moves: MoveSet?, ally: Int = -1): String? {
        val out = ArrayList<String>(); val g = GENS[base]; val m = read(moves, base)
        if (ally >= 0) out.add("# ${Roster.BASES[ally].name}\ndefault_ally = $ally\n")
        if (g != null && !samePlain(m, base)) {
            // a step: name -> its action number and where it goes on to (the action before it, or null = whatever it was; the next action)
            class Step(val action: Int, val ways: List<Pair<Int?, Int>>)
            val steps = LinkedHashMap<String, Step>()
            fun to(name: String, ways: List<Pair<Int?, Int>>) = steps.getOrPut(name) { Step(g.free[steps.size], ways) }.action
            fun step(k: String, a: Int = g.action[k] ?: 0) = to(k, listOf(null to a))
            fun again(l: List<String>) = to(l.joinToString(" "), l.drop(1).mapIndexed { i, x -> g.action.getValue(l[i]) to g.action.getValue(x) } + (null to g.action.getValue(l[0])))
            val rows = ArrayList<String>(); val packs = ArrayList<String>()
            // what follows skill x on button k. Pressing k would take k's motions, so a follow-up of k's own press needs a step too, and
            // a row that starts with it, to find its motions by (that row lies before x's own one, so the game never gets it)
            fun after(x: String, k: String) = moreOf(g, x, k).mapIndexed { i, e ->
                if (x == k || e[2] == 8) return@mapIndexed e
                val n = "$x${i + 2}"
                if (n !in steps) packs.add(row(BUTTONS.getValue(x).row, g.lv.getValue(x), listOf(intArrayOf(e[0], 0, BUTTONS.getValue(x).cmd))))
                intArrayOf(step(n, e[0]), e[1], e[2])
            }
            // a skill alone on another button brings along what follows it on \u25A1 or its own button
            for (k in SKILLS) {
                val l = m.skills.getValue(k); val b = BUTTONS.getValue(k)
                if (l.size == 1 && l[0] == k) continue
                rows.add(row(b.row, g.lv.getValue(k), if (l.size > 1) listOf(intArrayOf(again(l), 0, b.cmd)) else listOf(intArrayOf(step(l[0]), 0, b.cmd)) + after(l[0], k)))
            }
            if (m.chain != g.chain || m.finish != null) {
                val blows = (0 until m.chain).mapTo(ArrayList()) { intArrayOf(it, 0, 8) }
                if (m.finish != null) blows.add(intArrayOf(step(m.finish), 0, 8))
                rows.add(row(0, intArrayOf(0, 0, 0), blows, g.square))
            }
            out.add("# ${Roster.BASES[base].name}\n" + (packs + SKILLS.map { k -> row(BUTTONS.getValue(k).row, g.lv.getValue(k), listOf(intArrayOf(g.action.getValue(k), 0, BUTTONS.getValue(k).cmd)) + moreOf(g, k, k)) }).joinToString("\n"))
            out.add("# jurus\n" + rows.joinToString("\n"))
            for ((k, s) in steps) out.add("[[state]]\naction = ${s.action}\nname = \"$k\"\n[[state.phase]]\nmotion = [0, 0]\nattack = false\n" +
                s.ways.joinToString("") { (was, a) -> "[[state.phase.on]]\nwhen = \"frame\"\n${if (was == null) "" else "prev = [$was]\n"}action = $a\npack = true\n" })
        }
        return if (out.isNotEmpty()) out.joinToString("\n") else null
    }

    class Parsed(val base: Int, val moves: MoveSet, val ally: Int)
    private val ALLY = Regex("(?:^|\n)default_ally = (\\d{1,3})\n")
    private val STATE = Regex("\\[\\[state]]\naction = (\\d+)\nname = \"([A-Za-z0-9_ ]+)\"\n")
    private val ROW = Regex("\\[\\[row]]\nrow = (\\d)\n[^\\[]*lv = \\[[^\\]]*]\nentries = \\[(.*)]\n")
    private val ENTRY = Regex("\\[(\\d+), \\d+, 0x[0-9A-F]+]")
    /**
     * A moveset.toml of this page, read back. Null when anything in it is not what write() writes, so a check may call a file
     * right only when every line of it is known. base: the general the character is made from.
     */
    fun parse(text: String, base: Int): Parsed? {
        if (text.length > 4000) return null
        val a = ALLY.find(text)?.groupValues?.get(1)?.toInt() ?: -1; val g = GENS[base]
        if (a > 29) return null
        val tries = arrayListOf(plain(base))
        if (g != null && "[[row]]" in text) {
            val of = HashMap<Int, List<String>>(); for (k in SKILLS) of[g.action.getValue(k)] = listOf(k)
            val skills = LinkedHashMap(plain(base).skills); var chain = g.chain; var finish: String? = null
            for (s in STATE.findAll(text)) { val l = s.groupValues[2].split(' '); if (l.all { it in SKILLS }) of[s.groupValues[1].toInt()] = l }
            val at = text.indexOf("# jurus\n")
            for (r in ROW.findAll(if (at < 0) "" else text.substring(at))) {
                val acts = ENTRY.findAll(r.groupValues[2]).map { it.groupValues[1].toInt() }.toList(); val k = SKILLS.firstOrNull { BUTTONS.getValue(it).row == r.groupValues[1].toInt() }
                if (k != null) skills[k] = acts.filter { it in of }.flatMap { of.getValue(it) }      // the steps after a skill are no skills
                else { finish = acts.lastOrNull()?.let { of[it] }?.get(0); chain = acts.size - (if (finish != null) 1 else 0) }
            }
            tries.add(MoveSet(skills, chain, finish))
        }
        for (m in tries) if (write(base, m, a) == text) return Parsed(base, read(m, base), a)
        return null
    }
}
