package io.github.dezer04.sb3umodstudio.core

import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import java.io.File

/** Golden cases written by golden/make_golden.mjs from the web studio's JS; game files from -Dsb3u.files. */
object Golden {
    val root: File? = System.getProperty("sb3u.files")?.let(::File)?.takeIf { File(it, "nativeWii").isDirectory }
    private val dir = File(System.getProperty("sb3u.golden") ?: "src/test/resources/golden")

    fun read(rel: String): ByteArray = File(root, rel).readBytes()
    fun exists(rel: String): Boolean = File(root, rel).exists()
    fun list(rel: String): List<String> = (File(root, rel).list() ?: emptyArray()).sorted()

    class Case(val id: String, val sha: String, val json: String)

    fun cases(suite: String): List<Case> {
        val f = File(dir, "$suite.tsv")
        assumeTrue("golden suite $suite missing", f.exists())
        return f.readLines().filter { it.isNotEmpty() }.map { val p = it.split('\t', limit = 3); Case(p[0], p[1], p.getOrElse(2) { "" }) }
    }

    /** every case of a suite: compute(id) -> the value whose JSON must match; failures listed together */
    fun check(suite: String, needFiles: Boolean = true, filter: (Case) -> Boolean = { true }, compute: (String) -> Any?) {
        if (needFiles) assumeTrue("game files not found (sb3u.files)", root != null)
        val fails = ArrayList<String>()
        var n = 0
        for (c in cases(suite).filter(filter)) {
            n++
            val s = try { Json.stringify(compute(c.id)) } catch (e: Throwable) { fails.add("${c.id}: ${e}\n" + e.stackTrace.take(6).joinToString("\n")); continue }
            if (sha256Hex(s) == c.sha) continue
            if (c.json.isNotEmpty()) {
                var k = 0
                while (k < s.length && k < c.json.length && s[k] == c.json[k]) k++
                fails.add("${c.id}: differs at $k\n  js:     …${c.json.substring(maxOf(0, k - 60), minOf(c.json.length, k + 140))}\n  kotlin: …${s.substring(maxOf(0, k - 60), minOf(s.length, k + 140))}")
            } else fails.add("${c.id}: hash differs; kotlin: ${s.take(400)}")
        }
        println("$suite: $n cases, ${fails.size} failed")
        if (fails.isNotEmpty()) fail("$suite: ${fails.size}/$n cases differ\n" + fails.take(8).joinToString("\n"))
    }

    fun sha(b: ByteArray) = sha256Hex(b)
    fun sha(a: FloatArray?) = a?.let { sha256Hex(LE.f32(it)) }
    fun sha(a: DoubleArray?) = a?.let { sha256Hex(LE.f64(it)) }

    /** golden/make_golden.mjs synth() */
    fun synth(kind: String, n: Int, seed: Long = 2463534242L): ByteArray {
        val out = ByteArray(n)
        var x = seed.toInt()
        for (i in 0 until n) {
            x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5)
            val r = x.toLong() and 0xFFFFFFFFL
            out[i] = when (kind) {
                "random" -> (r and 255).toInt()
                "text" -> (97 + (r % 7)).toInt()
                "runs" -> if ((i shr 9) and 3 != 0) (r and 3).toInt() else 0
                else -> 0
            }.toByte()
        }
        return out
    }
}
