// What the "Suara" panel shows and works out (suara.js without its page): the list of a group with its filter, and the
// settings of a sound that is brought in: which part is used, the volume, the loop, what there is to say about the result.
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.Dspw
import io.github.dezer04.sb3umodstudio.core.Game
import io.github.dezer04.sb3umodstudio.core.JsMath
import io.github.dezer04.sb3umodstudio.core.Pcm
import io.github.dezer04.sb3umodstudio.core.SoundList
import io.github.dezer04.sb3umodstudio.core.idFixed

class SoundRow(val path: String, val name: SoundList.Name) {
    val title get() = name.title
    val group get() = name.group
    val file get() = name.file
    // "001" means the line, not the character's own number in every file name
    private val short = (name.title + " " + name.file.replace(OWN, "")).lowercase()
    private val long = (name.title + " " + name.file).lowercase()
    fun has(q: String) = (if (DIGITS.containsMatchIn(q)) long else short).contains(q)
    private companion object { val OWN = Regex("^3[hs]\\d{3}_"); val DIGITS = Regex("_|[^0-9][0-9]|[0-9][^0-9]") }
}

object SoundPanel {
    /** the longest song of the game: 4:57 */
    const val LONGEST = 297
    const val LIBRARY_MAX = 64L shl 20
    const val MINE = "@mine"
    const val NEW = "@new"
    val KINDS = listOf("voice" to "Suara karakter", "music" to "Musik", "event" to "Cutscene")
    private fun order(kind: String) = when (kind) { "voice" -> SoundList.VOICE_GROUPS; "music" -> SoundList.MUSIC_GROUPS; else -> SoundList.EVENT_GROUPS }

    /** 3,7 dtk · 4:57 */
    fun time(s: Double): String = if (s < 60) idFixed(s, 1) + " dtk" else JsMath.round(s).toLong().let { "${it / 60}:${(it % 60).toString().padStart(2, '0')}" }
    fun size(n: Long): String = if (n < 1_000_000) "${maxOf(1L, JsMath.round(n / 1024.0).toLong())} KB" else idFixed(n / 1048576.0, 1) + " MB"

    /** the sounds of a group ("voice" needs the character), in the order they are shown */
    fun list(game: Game, kind: String, char: String?): List<SoundRow> {
        fun names(dir: String, prefix: String = "") = game.soundFiles(dir).filter { it.endsWith(".dspw", true) && it.startsWith(prefix) }.map { "$dir/$it" }
        val paths = when (kind) {
            "music" -> names(SoundList.MUSIC_DIR); "event" -> names(SoundList.EVENT_DIR)
            else -> if (char == null) emptyList() else SoundList.voiceDirs(char).flatMap { names(it.dir, it.prefix) }
        }
        val o = order(kind)
        return paths.map { SoundRow(it, SoundList.name(it, Chars::name)) }.sortedBy { o.indexOf(it.group) }
    }
    /** the choices of the group menu (value, text) */
    fun groups(rows: List<SoundRow>, kind: String, char: String?): List<Pair<String, String>> = buildList {
        add("" to "Semua")
        if (kind == "event" && char != null && rows.any { it.name.pl == char }) add(MINE to "Cerita " + Chars.name(char))
        for (g in order(kind)) if (rows.any { it.group == g }) add(g to g)
        add(NEW to "Yang diganti")
    }
    fun filter(rows: List<SoundRow>, query: String, group: String, char: String?, replaced: Set<String>): List<SoundRow> {
        val q = query.trim().lowercase()
        return rows.filter { (q.isEmpty() || it.has(q)) && (group.isEmpty() || when (group) { NEW -> it.path in replaced; MINE -> it.name.pl == char; else -> it.group == group }) }
    }
    /** "Oichi · 12 dari 402 suara · di mod: 3 suara, 14,2 MB" */
    fun count(kind: String, char: String?, shown: Int, all: Int, inMod: Int, bytes: Long): String {
        if (all == 0) return ""
        val what = when (kind) { "voice" -> "suara"; "music" -> "lagu"; else -> "trek" }
        return (if (kind == "voice" && char != null) Chars.name(char) + " · " else "") + (if (shown == all) "$shown" else "$shown dari $all") + " $what" + if (inMod > 0) " · di mod: $inMod suara, ${size(bytes)}" else ""
    }
    /** from 85 % of what the Mod Library takes */
    fun full(bytes: Long): String? = if (bytes <= LIBRARY_MAX * 0.85) null else "Batas Mod Library ${LIBRARY_MAX shr 20} MB. " +
        if (bytes > LIBRARY_MAX) "Mod ini sudah terlalu besar untuk dikirim: kurangi atau perpendek lagunya." else "Sudah hampir penuh."
    fun overLimit(bytes: Long): String? = if (bytes <= LIBRARY_MAX) null else
        "Suara di mod ini sudah ${size(bytes)}. Batas Mod Library ${LIBRARY_MAX shr 20} MB, jadi mod ini belum bisa dikirim ke sana."

    /** the line under the title of an open sound */
    fun about(n: SoundList.Name, i: Dspw.Info): String = (if (n.kind == "music") "Musik" else if (n.kind == "event") "Cutscene" else n.owner?.let { Chars.name(it) } ?: "Suara") +
        " · ${n.file} · ${time(i.seconds)} · ${if (i.channels > 1) "stereo" else "mono"}" + (i.loop?.let { " · berulang dari ${time(it.start.toDouble() / i.rate)}" } ?: "")
    fun lengthRule(kind: String, i: Dspw.Info): String = if (kind == "music") "Panjang lagu bebas, titik ulangnya bisa diatur."
        else "Panjangnya tetap ${time(i.seconds)}: yang lebih pendek ditambah hening, yang lebih panjang dipotong."
    /** seconds a recording may take */
    fun recordMax(kind: String, i: Dspw.Info): Double = if (kind == "music") 600.0 else maxOf(20.0, i.seconds * 3)

    /** "12,5" or "12.5" as a number of seconds; null = no number */
    fun number(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
}

/**
 * The settings, in samples of the sound that was brought in. from: where a song jumps back to; same: keep the length and
 * the loop of the original song.
 */
data class SoundParams(val start: Int, val end: Int, val gain: Double = 0.0, val smooth: Boolean = true, val same: Boolean = false, val loopOn: Boolean = false, val from: Int = start)

class SoundHint(val text: String, val warn: Boolean)

/** a sound that replaces the one of `info`: the rules for its settings, and what they come to */
class SoundWork(val kind: String, val info: Dspw.Info, val name: String, val samples: Int, val range: Pcm.Range, mic: Boolean) {
    val music get() = kind == "music"
    val rate = info.rate.toInt()
    /** silence around it was cut off when it came in (voices and recordings) */
    val trimmed = (mic || kind == "voice") && range.end - range.start < samples
    val first = (if (trimmed) range.start else 0).let { SoundParams(it, if (trimmed) range.end else samples, loopOn = info.loop != null, from = it) }

    /** the length and the loop stay those of the original */
    fun fixed(p: SoundParams) = !music || p.same
    fun cut(p: SoundParams) = Pcm.Cut(p.start, p.end, p.gain, smooth = p.smooth, length = if (fixed(p)) info.samples.toInt() else null, loop = if (fixed(p)) info.loop else null,
        loopFrom = if (!fixed(p) && p.loopOn) p.from else null)
    /** the jump's target stays inside the part */
    fun settle(p: SoundParams): SoundParams { val f = maxOf(p.start, minOf(maxOf(p.start, p.end - 100), p.from)); return if (f == p.from) p else p.copy(from = f) }
    fun start(p: SoundParams, v: Int) = settle(p.copy(start = minOf(maxOf(v, 0), p.end - 100)))
    fun end(p: SoundParams, v: Int) = settle(p.copy(end = maxOf(minOf(v, samples), p.start + 100)))
    fun from(p: SoundParams, v: Int) = settle(p.copy(from = v))
    fun trim(p: SoundParams) = settle(p.copy(start = range.start, end = range.end))
    fun samplesOf(seconds: Double) = JsMath.round(seconds * rate).coerceIn(-1e9, 1e9).toInt()
    /** what a field shows: up to three decimals */
    fun field(s: Int): String = idFixed(s.toDouble() / rate, 3).replace(".", "").trimEnd('0').trimEnd(',')
    /** the mark "Ulang dari" is there to move */
    fun hasFrom(p: SoundParams) = music && !p.same && p.loopOn
    fun loops(p: SoundParams) = if (p.same) info.loop != null else p.loopOn
    fun hasSeam(p: SoundParams) = music && loops(p)
    /** the last sample that is heard */
    fun last(p: SoundParams) = if (fixed(p)) minOf(p.end.toLong(), p.start + info.samples).toInt() else p.end
    fun bytes(p: SoundParams) = Dspw.size(if (fixed(p)) info.samples else (p.end - p.start).toLong(), info.channels)

    /** the volume that makes the used part (own, the level of start until last()) as loud as the original; null = can't, with the reason */
    fun matched(p: SoundParams, orig: Pcm.Level, own: Pcm.Level): SoundParams? =
        if (orig.loud < -60 || own.loud < -80) null else p.copy(gain = maxOf(-24.0, minOf(24.0, JsMath.round((orig.loud - own.loud) * 2) / 2)))
    fun noMatch(own: Pcm.Level) = if (own.loud < -80) "Bagian ini hening." else "Suara aslinya hampir hening, jadi tidak bisa disamakan."

    fun hints(p: SoundParams, orig: Pcm.Level?, r: Pcm.Result): List<SoundHint> = buildList {
        val i = r.info; val t = SoundPanel::time
        fun say(s: String) { add(SoundHint(s, false)) }
        fun warn(s: String) { add(SoundHint(s, true)) }
        if (trimmed && p.start == range.start && p.end == range.end) say("Hening di awal dan akhir sudah dibuang.")
        if (i.cut > 0) warn("Lebih panjang dari aslinya: ${t(i.cut.toDouble() / rate)} terakhir dipotong. Geser Mulai kalau mau bagian lain.")
        if (i.padded > rate / 20.0) say("Lebih pendek dari aslinya: ${t(i.padded.toDouble() / rate)} hening ditambahkan di akhir.")
        if (i.limited > 6) warn("Volumenya terlalu tinggi: bagian keras ditekan ${idFixed(i.limited, 0)} dB supaya tidak pecah. Turunkan sedikit kalau terdengar aneh.")
        if (i.loud < -50) warn("Hampir tidak ada suara di bagian ini.")
        else if (orig != null && orig.loud > -60 && Math.abs(i.loud - orig.loud) > 6) warn("Jauh lebih ${if (i.loud > orig.loud) "keras" else "pelan"} dari aslinya. Tekan Samakan volume.")
        val l = r.loop
        if (music && l != null && (l.end - l.start).toDouble() / rate < 8.5)
            warn("Bagian yang diulang hanya ${t((l.end - l.start).toDouble() / rate)}. Lagu asli mengulang paling pendek setengah menit, yang sependek ini belum dicoba.")
        if (music && !p.same && i.seconds > SoundPanel.LONGEST + 1) warn("Lebih panjang dari lagu terpanjang di game (${t(SoundPanel.LONGEST.toDouble())}). Belum dicoba, jadi tes dulu di game.")
    }
    /** what the change list says about it */
    fun note(p: SoundParams, seconds: Double): String {
        val lp = !fixed(p) && p.loopOn; val used = (p.end - p.start).toDouble() / rate; val back = (p.from - p.start).toDouble() / rate
        return "$name · ${SoundPanel.time(if (lp) used else seconds)}" + if (lp) ", berulang dari ${if (back < 0.05) "awal" else SoundPanel.time(back)}" else ""
    }
}
