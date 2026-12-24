package io.github.dezer04.sb3umodstudio.core.gl

/** triangles as lines, every edge once (three.js's wireframe geometry) */
object Wires {
    fun of(index: IntArray): IntArray {
        val seen = HashSet<Long>(index.size); val out = IntArray(index.size * 2); var n = 0
        var t = 0
        while (t + 2 < index.size) {
            for (k in 0 until 3) {
                val a = index[t + k]; val b = index[t + (k + 1) % 3]
                if (a != b && seen.add((minOf(a, b).toLong() shl 32) or maxOf(a, b).toLong())) { out[n++] = a; out[n++] = b }
            }
            t += 3
        }
        return out.copyOf(n)
    }
}
