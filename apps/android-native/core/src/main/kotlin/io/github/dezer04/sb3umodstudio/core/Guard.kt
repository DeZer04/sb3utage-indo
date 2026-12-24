// Bounded reading for the mod check (verify.js guard()). The readers of this module either throw when they leave the
// data (a Java array does by itself) or give 0 there, as the JS helpers do on a typed array; while the check runs they
// must throw in both cases: the game reads whatever lies behind the data.
package io.github.dezer04.sb3umodstudio.core

/** a read outside the data: what the game would do with it is unknown */
class Outside(at: Long, len: Long, size: Long, what: String = "") : IllegalArgumentException(
    "${if (what.isNotEmpty()) "$what " else ""}menunjuk ke luar data (posisi ${hexX(at)}${if (len > 1) " + ${num(len)} byte" else ""}, datanya hanya ${hexX(size)})") {
    companion object {
        /** '0x' + (v >>> 0) in capitals */
        fun hexX(v: Long) = "0x" + java.lang.Long.toHexString(v and 0xFFFFFFFFL).uppercase()
        fun num(v: Long) = idNum(v)
    }
}

/** toLocaleString('id-ID') of a whole number: 12.345 */
fun idNum(v: Long): String {
    val s = Math.abs(v).toString(); val sb = StringBuilder(if (v < 0) "-" else "")
    for (i in s.indices) { if (i > 0 && (s.length - i) % 3 == 0) sb.append('.'); sb.append(s[i]) }
    return sb.toString()
}
fun idNum(v: Int) = idNum(v.toLong())
/** toLocaleString('id-ID') with a fixed number of decimals: 1.234,5 */
fun idFixed(v: Double, digits: Int): String {
    val s = jsFixed(Math.abs(v), digits); val at = s.indexOf('.'); val whole = if (at < 0) s else s.substring(0, at)
    val out = idNum(whole.toLong()) + if (at < 0) "" else "," + s.substring(at + 1)
    return if (v < 0 && out.any { it in '1'..'9' }) "-$out" else out
}

/** a reader that would run (nearly) for ever on this data: the check ends here and calls the data stuck */
class Stuck : RuntimeException("macet")

object Guard {
    private val on = ThreadLocal<Boolean>()
    val strict: Boolean get() = on.get() == true
    fun <T> strict(fn: () -> T): T {
        val was = on.get()
        on.set(true)
        try { return fn() } finally { if (was == true) on.set(true) else on.remove() }
    }
    /** a check that runs for ever is told to stop from another thread (VerifyRun): long loops ask here */
    fun tick() { if (Thread.currentThread().isInterrupted) throw InterruptedException("berhenti") }

    private val NUMS = Regex("\\d+")
    /** the index and the length of a Java out-of-bounds error, as the JS guard words it */
    fun outside(e: IndexOutOfBoundsException, size: Int): Outside {
        val m = e.message ?: ""
        val n = NUMS.findAll(m).map { it.value.toLong() }.toList()
        val neg = m.contains("ndex -") || m.contains("index=-")
        val i = if (m.contains("length=")) n.getOrNull(1) else n.getOrNull(0)      // Android: "length=10; index=12"
        return Outside((i ?: size.toLong()).let { if (neg) -it else it }, 1, size.toLong())
    }
}
