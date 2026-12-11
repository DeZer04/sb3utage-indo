// Picking in the 3D views (three.js Raycaster on a SkinnedMesh, in plain math): a ray from the camera through a screen
// point against the triangles of the posed meshes (CPU skinning with the same bone matrices as the GPU), honouring the
// material side. Column-major 4x4 matrices as DoubleArray(16).
package io.github.dezer04.sb3umodstudio.core.gl

import io.github.dezer04.sb3umodstudio.core.Geometry
import io.github.dezer04.sb3umodstudio.core.Lmt

class Hit(val draw: Int, val face: Int, val distance: Double, val u: Double, val v: Double)

object Picking {
    /** a world-space ray (origin, unit direction) through normalized device coordinates (x, y in -1..1, y up) */
    fun ray(cam: ViewerCamera, ndcX: Double, ndcY: Double): Pair<DoubleArray, DoubleArray> {
        val inv = Lmt.invert(Lmt.mul(cam.projection(), cam.view()))
        fun unproject(z: Double): DoubleArray {
            val x = inv[0] * ndcX + inv[4] * ndcY + inv[8] * z + inv[12]; val y = inv[1] * ndcX + inv[5] * ndcY + inv[9] * z + inv[13]
            val zz = inv[2] * ndcX + inv[6] * ndcY + inv[10] * z + inv[14]; val w = inv[3] * ndcX + inv[7] * ndcY + inv[11] * z + inv[15]
            return doubleArrayOf(x / w, y / w, zz / w)
        }
        val o = cam.position.copyOf(); val f = unproject(0.5)
        val d = doubleArrayOf(f[0] - o[0], f[1] - o[1], f[2] - o[2]); val l = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        return o to doubleArrayOf(d[0] / l, d[1] / l, d[2] / l)
    }

    /** skinned positions of a geometry (bone matrices = world x inverse bind; null = the bind pose) */
    fun skinned(g: Geometry, boneMats: List<DoubleArray>?): FloatArray {
        if (boneMats == null) return g.pos
        val out = FloatArray(g.pos.size)
        for (v in 0 until g.pos.size / 3) {
            val x = g.pos[v * 3].toDouble(); val y = g.pos[v * 3 + 1].toDouble(); val z = g.pos[v * 3 + 2].toDouble()
            var ax = 0.0; var ay = 0.0; var az = 0.0
            for (k in 0 until 4) {
                val w = g.skinW[v * 4 + k].toDouble(); if (w == 0.0) continue
                val M = boneMats.getOrNull(g.skinI[v * 4 + k]) ?: continue
                ax += w * (M[0] * x + M[4] * y + M[8] * z + M[12]); ay += w * (M[1] * x + M[5] * y + M[9] * z + M[13]); az += w * (M[2] * x + M[6] * y + M[10] * z + M[14])
            }
            out[v * 3] = ax.toFloat(); out[v * 3 + 1] = ay.toFloat(); out[v * 3 + 2] = az.toFloat()
        }
        return out
    }

    /**
     * the nearest triangle hit: meshes = (draw index, positions, index buffer, uv or null, side 0 front / 1 back / 2 both);
     * u, v = the hit's texture coordinates (interpolated UV0)
     */
    fun pick(origin: DoubleArray, dir: DoubleArray, meshes: List<PickMesh>): Hit? {
        var best: Hit? = null
        for (m in meshes) {
            val p = m.pos; val idx = m.index
            var t = 0
            while (t + 2 < idx.size) {
                val a = idx[t]; val b = idx[t + 1]; val c = idx[t + 2]
                val ax = p[a * 3].toDouble(); val ay = p[a * 3 + 1].toDouble(); val az = p[a * 3 + 2].toDouble()
                val e1x = p[b * 3] - ax; val e1y = p[b * 3 + 1] - ay; val e1z = p[b * 3 + 2] - az
                val e2x = p[c * 3] - ax; val e2y = p[c * 3 + 1] - ay; val e2z = p[c * 3 + 2] - az
                // the face normal decides front / back (counter-clockwise front, as the GPU culls)
                val nx = e1y * e2z - e1z * e2y; val ny = e1z * e2x - e1x * e2z; val nz = e1x * e2y - e1y * e2x
                val facing = -(nx * dir[0] + ny * dir[1] + nz * dir[2])
                if ((m.side == 0 && facing <= 0) || (m.side == 1 && facing >= 0)) { t += 3; continue }
                val px = dir[1] * e2z - dir[2] * e2y; val py = dir[2] * e2x - dir[0] * e2z; val pz = dir[0] * e2y - dir[1] * e2x
                val det = e1x * px + e1y * py + e1z * pz
                if (Math.abs(det) < 1e-12) { t += 3; continue }
                val inv = 1 / det
                val sx = origin[0] - ax; val sy = origin[1] - ay; val sz = origin[2] - az
                val u = (sx * px + sy * py + sz * pz) * inv
                if (u < 0 || u > 1) { t += 3; continue }
                val qx = sy * e1z - sz * e1y; val qy = sz * e1x - sx * e1z; val qz = sx * e1y - sy * e1x
                val v = (dir[0] * qx + dir[1] * qy + dir[2] * qz) * inv
                if (v < 0 || u + v > 1) { t += 3; continue }
                val dist = (e2x * qx + e2y * qy + e2z * qz) * inv
                if (dist > 0 && (best == null || dist < best.distance)) {
                    var tu = 0.0; var tv = 0.0
                    m.uv?.let { uv -> val w0 = 1 - u - v
                        tu = w0 * uv[a * 2] + u * uv[b * 2] + v * uv[c * 2]; tv = w0 * uv[a * 2 + 1] + u * uv[b * 2 + 1] + v * uv[c * 2 + 1] }
                    best = Hit(m.draw, t / 3, dist, tu, tv)
                }
                t += 3
            }
        }
        return best
    }
}

class PickMesh(val draw: Int, val pos: FloatArray, val index: IntArray, val uv: FloatArray?, val side: Int)
