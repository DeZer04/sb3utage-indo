// JavaScript semantics the ported code depends on, so the Kotlin results match the web studio bit for bit:
// Math.hypot (V8's scaled Kahan sum), Number -> string, JSON.stringify (with indent) and a JSON reader.
package io.github.dezer04.sb3umodstudio.core

import java.math.BigDecimal
import java.math.MathContext

object JsMath {
    /** V8's Math.hypot: abs values scaled by the largest, Kahan-summed squares */
    fun hypot(vararg v: Double): Double {
        var max = 0.0
        var nan = false
        for (x in v) { val a = Math.abs(x); if (a.isNaN()) nan = true else if (a > max) max = a }
        if (max == Double.POSITIVE_INFINITY) return Double.POSITIVE_INFINITY
        if (nan) return Double.NaN
        if (max == 0.0) return 0.0
        var sum = 0.0
        var comp = 0.0
        for (x in v) {
            val n = Math.abs(x) / max
            val summand = n * n - comp
            val prelim = sum + summand
            comp = (prelim - sum) - summand
            sum = prelim
        }
        return Math.sqrt(sum) * max
    }
    fun hypot3(a: Double, b: Double, c: Double): Double = hypot(a, b, c)
    /** Math.round: floor(x + 0.5) with JS's exact tie handling */
    fun round(x: Double): Double {
        if (x.isNaN() || x.isInfinite()) return x
        val f = Math.floor(x)
        return if (x - f >= 0.5) f + 1 else f
    }
    fun roundI(x: Double): Int = round(x).toInt()
    /** ToInt32 of a double (JS bit operators) */
    fun toInt32(x: Double): Int {
        if (x.isNaN() || x.isInfinite()) return 0
        val t = if (x < 0) Math.ceil(x) else Math.floor(x)
        val m = BigDecimal(t).toBigInteger().toLong()      // |t| < 2^63 for game values
        return m.toInt()
    }
}

/** JS Number.prototype.toString() for a double */
fun jsNum(d: Double): String {
    if (d.isNaN()) return "NaN"
    if (d == Double.POSITIVE_INFINITY) return "Infinity"
    if (d == Double.NEGATIVE_INFINITY) return "-Infinity"
    if (d == 0.0) return "0"
    if (d < 0) return "-" + jsNum(-d)
    if (d == Math.floor(d) && d < 1e21) {
        if (d < 9.007199254740992E15) return d.toLong().toString()
    }
    var bd = BigDecimal(java.lang.Double.toString(d)).stripTrailingZeros()
    // Java may pick 2 digits where 1 rounds to the same double; JS takes the shortest
    if (bd.precision() == 2) {
        val one = bd.round(MathContext(1))
        if (one.toDouble() == d) bd = one.stripTrailingZeros()
    }
    val digits = bd.unscaledValue().toString()
    val k = digits.length
    val n = k - bd.scale()                  // value = 0.digits * 10^n
    return when {
        n in k..21 -> digits + "0".repeat(n - k)
        n in 1..21 -> digits.substring(0, n) + "." + digits.substring(n)
        n in -5..0 -> "0." + "0".repeat(-n) + digits
        else -> {
            val e = n - 1
            val es = if (e >= 0) "+$e" else "$e"
            if (k == 1) digits + "e" + es else digits[0] + "." + digits.substring(1) + "e" + es
        }
    }
}
fun jsNum(f: Float): String = jsNum(f.toDouble())
fun jsNum(i: Int): String = i.toString()
fun jsNum(l: Long): String = l.toString()

/**
 * JSON.stringify for Kotlin values: Map (insertion order), List / arrays, String, numbers (Float widened exactly, as a
 * JS number read from a Float32Array), Boolean, null. `indent` like JSON.stringify(v, null, indent).
 */
object Json {
    fun stringify(v: Any?, indent: Int = 0): String {
        val sb = StringBuilder()
        write(sb, v, if (indent > 0) " ".repeat(indent) else "", "")
        return sb.toString()
    }

    fun quote(s: String, sb: StringBuilder = StringBuilder()): StringBuilder {
        sb.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\b' -> sb.append("\\b")
                c == '\u000C' -> sb.append("\\f")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 -> sb.append("\\u").append(String.format("%04x", c.code))
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { sb.append(c).append(s[i + 1]); i++ }
                Character.isSurrogate(c) -> sb.append("\\u").append(String.format("%04x", c.code))
                else -> sb.append(c)
            }
            i++
        }
        return sb.append('"')
    }

    private fun num(d: Double): String = if (d.isNaN() || d.isInfinite()) "null" else jsNum(d)

    private fun write(sb: StringBuilder, v: Any?, gap: String, ind: String) {
        when (v) {
            null -> sb.append("null")
            is String -> quote(v, sb)
            is Boolean -> sb.append(if (v) "true" else "false")
            is Int -> sb.append(v)
            is Long -> sb.append(v)
            is Short -> sb.append(v.toInt())
            is Byte -> sb.append(v.toInt())
            is Float -> sb.append(num(v.toDouble()))
            is Double -> sb.append(num(v))
            is Map<*, *> -> {
                val entries = v.entries.filter { it.value !== Undefined }
                if (entries.isEmpty()) { sb.append("{}"); return }
                val inner = ind + gap
                sb.append('{')
                entries.forEachIndexed { i, e ->
                    if (i > 0) sb.append(',')
                    if (gap.isNotEmpty()) sb.append('\n').append(inner)
                    quote(e.key.toString(), sb).append(':')
                    if (gap.isNotEmpty()) sb.append(' ')
                    write(sb, e.value, gap, inner)
                }
                if (gap.isNotEmpty()) sb.append('\n').append(ind)
                sb.append('}')
            }
            is Iterable<*> -> writeList(sb, v.toList(), gap, ind)
            is IntArray -> writeList(sb, v.toList(), gap, ind)
            is FloatArray -> writeList(sb, v.toList(), gap, ind)
            is DoubleArray -> writeList(sb, v.toList(), gap, ind)
            is LongArray -> writeList(sb, v.toList(), gap, ind)
            is Array<*> -> writeList(sb, v.toList(), gap, ind)
            is JsonValue -> write(sb, v.toJson(), gap, ind)
            else -> quote(v.toString(), sb)
        }
    }

    private fun writeList(sb: StringBuilder, l: List<*>, gap: String, ind: String) {
        if (l.isEmpty()) { sb.append("[]"); return }
        val inner = ind + gap
        sb.append('[')
        l.forEachIndexed { i, x ->
            if (i > 0) sb.append(',')
            if (gap.isNotEmpty()) sb.append('\n').append(inner)
            write(sb, if (x === Undefined) null else x, gap, inner)
        }
        if (gap.isNotEmpty()) sb.append('\n').append(ind)
        sb.append(']')
    }

    /** JSON text -> LinkedHashMap / ArrayList / String / Double / Boolean / null */
    fun parse(s: String): Any? {
        val p = Parser(s)
        p.ws()
        val v = p.value()
        p.ws()
        if (p.i != s.length) throw IllegalArgumentException("JSON: trailing text at ${p.i}")
        return v
    }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++ }
        fun value(): Any? {
            if (i >= s.length) throw IllegalArgumentException("JSON: unexpected end")
            return when (s[i]) {
                '{' -> {
                    i++; ws()
                    val m = LinkedHashMap<String, Any?>()
                    if (s[i] == '}') { i++; return m }
                    while (true) {
                        ws(); val k = str(); ws(); expect(':'); ws()
                        m[k] = value(); ws()
                        if (s[i] == ',') { i++; continue }
                        expect('}'); return m
                    }
                    @Suppress("UNREACHABLE_CODE") m
                }
                '[' -> {
                    i++; ws()
                    val l = ArrayList<Any?>()
                    if (s[i] == ']') { i++; return l }
                    while (true) {
                        ws(); l.add(value()); ws()
                        if (s[i] == ',') { i++; continue }
                        expect(']'); return l
                    }
                    @Suppress("UNREACHABLE_CODE") l
                }
                '"' -> str()
                't' -> { lit("true"); true }
                'f' -> { lit("false"); false }
                'n' -> { lit("null"); null }
                else -> number()
            }
        }
        fun expect(c: Char) { if (i >= s.length || s[i] != c) throw IllegalArgumentException("JSON: '$c' expected at $i"); i++ }
        fun lit(w: String) { if (!s.startsWith(w, i)) throw IllegalArgumentException("JSON: bad literal at $i"); i += w.length }
        fun number(): Double {
            val st = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
            return s.substring(st, i).toDouble()
        }
        fun str(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        when (val e = s[i++]) {
                            'n' -> sb.append('\n'); 'r' -> sb.append('\r'); 't' -> sb.append('\t'); 'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C'); '/' -> sb.append('/'); '\\' -> sb.append('\\'); '"' -> sb.append('"')
                            'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> throw IllegalArgumentException("JSON: escape \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }
    }
}

/** a map value that JSON.stringify leaves out (a JS property set to undefined) */
object Undefined

/** objects that know their JSON form */
interface JsonValue { fun toJson(): Any? }

/** ordered map literal helper */
fun jo(vararg kv: Pair<String, Any?>): LinkedHashMap<String, Any?> = linkedMapOf(*kv)
