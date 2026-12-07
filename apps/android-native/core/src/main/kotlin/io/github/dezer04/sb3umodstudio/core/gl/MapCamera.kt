// The map viewer's camera, culling, gimmick clock and lights (mapviewer.js, with three.js's Euler / Quaternion /
// Matrix4 math reproduced): a fly camera (yaw, pitch, position), the LOD split and draw distance, the mission's light
// sets in view space. Column-major 4x4 matrices as DoubleArray(16).
package io.github.dezer04.sb3umodstudio.core.gl

import io.github.dezer04.sb3umodstudio.core.JsMath
import io.github.dezer04.sb3umodstudio.core.MapData
import io.github.dezer04.sb3umodstudio.core.MapLighting
import io.github.dezer04.sb3umodstudio.core.MissionStart

object Three {
    /** Matrix4.invert of three.js r170 (its own cofactor order) */
    fun invert(t: DoubleArray): DoubleArray {
        val e = t[0]; val n = t[1]; val i = t[2]; val r = t[3]; val s = t[4]; val a = t[5]; val o = t[6]; val l = t[7]; val c = t[8]; val h = t[9]
        val u = t[10]; val d = t[11]; val p = t[12]; val m = t[13]; val f = t[14]; val g = t[15]
        val v = h * f * l - m * u * l + m * o * d - a * f * d - h * o * g + a * u * g; val w = p * u * l - c * f * l - p * o * d + s * f * d + c * o * g - s * u * g
        val x = c * m * l - p * h * l + p * a * d - s * m * d - c * a * g + s * h * g; val y = p * h * o - c * m * o - p * a * u + s * m * u + c * a * f - s * h * f
        val M = e * v + n * w + i * x + r * y
        if (M == 0.0) return DoubleArray(16)
        val S = 1 / M
        return doubleArrayOf(v * S, (m * u * r - h * f * r - m * i * d + n * f * d + h * i * g - n * u * g) * S, (a * f * r - m * o * r + m * i * l - n * f * l - a * i * g + n * o * g) * S,
            (h * o * r - a * u * r - h * i * l + n * u * l + a * i * d - n * o * d) * S, w * S, (c * f * r - p * u * r + p * i * d - e * f * d - c * i * g + e * u * g) * S,
            (p * o * r - s * f * r - p * i * l + e * f * l + s * i * g - e * o * g) * S, (s * u * r - c * o * r + c * i * l - e * u * l - s * i * d + e * o * d) * S, x * S,
            (p * h * r - c * m * r - p * n * d + e * m * d + c * n * g - e * h * g) * S, (s * m * r - p * a * r + p * n * l - e * m * l - s * n * g + e * a * g) * S,
            (c * a * r - s * h * r - c * n * l + e * h * l + s * n * d - e * a * d) * S, y * S, (c * m * i - p * h * i + p * n * u - e * m * u - c * n * f + e * h * f) * S,
            (p * a * i - s * m * i - p * n * o + e * m * o + s * n * f - e * a * f) * S, (s * h * i - c * a * i + c * n * o - e * h * o - s * n * u + e * a * u) * S)
    }
    /** Quaternion.setFromEuler, order YXZ */
    fun quatYXZ(x: Double, y: Double, z: Double): DoubleArray {
        val l = StrictMath.cos(x / 2); val c = StrictMath.cos(y / 2); val h = StrictMath.cos(z / 2); val u = StrictMath.sin(x / 2); val d = StrictMath.sin(y / 2); val p = StrictMath.sin(z / 2)
        return doubleArrayOf(u * c * h + l * d * p, l * d * h - u * c * p, l * c * p - u * d * h, l * c * h + u * d * p)
    }
    /** new THREE.Color(hex): sRGB to linear (ColorManagement on; the studio renders with a linear output, so it shows these) */
    fun hexD(h: Int): DoubleArray = doubleArrayOf(((h shr 16) and 255) / 255.0, ((h shr 8) and 255) / 255.0, (h and 255) / 255.0)
        .map { c -> if (c < 0.04045) c * 0.0773993808 else Math.pow(c * 0.9478672986 + 0.0521327014, 2.4) }.toDoubleArray()
    fun hex(h: Int): FloatArray = hexD(h).map { it.toFloat() }.toFloatArray()
    /** Vector3.normalize (multiplyScalar(1 / length)) */
    fun normalize(x: Double, y: Double, z: Double): DoubleArray { val k = 1 / Math.sqrt(x * x + y * y + z * z).let { if (it == 0.0) 1.0 else it }; return doubleArrayOf(x * k, y * k, z * k) }
    /** Vector3.normalize().transformDirection(m) */
    fun transformDirection(d: List<Double>, m: DoubleArray): DoubleArray {
        // Vector3.normalize = divideScalar(length || 1) = multiplyScalar(1 / length)
        val k0 = 1 / Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).let { if (it == 0.0) 1.0 else it }
        val e = d[0] * k0; val n = d[1] * k0; val i = d[2] * k0
        val x = m[0] * e + m[4] * n + m[8] * i; val y = m[1] * e + m[5] * n + m[9] * i; val z = m[2] * e + m[6] * n + m[10] * i
        val k = 1 / Math.sqrt(x * x + y * y + z * z).let { if (it == 0.0) 1.0 else it }
        return doubleArrayOf(x * k, y * k, z * k)
    }
}

class MapCamera(var fov: Double = 55.0, var aspect: Double = 1.0, var near: Double = 20.0, var far: Double = 400000.0) {
    val position = DoubleArray(3)
    var yaw = 0.0
    var pitch = -0.25
    var speed = 2000.0

    /** the camera's world matrix (rotation order YXZ) and the view matrix (its inverse), as three.js computes them */
    fun world(): DoubleArray = MapData.compose(position, Three.quatYXZ(pitch, yaw, 0.0), doubleArrayOf(1.0, 1.0, 1.0))
    fun view(): DoubleArray = Three.invert(world())
    fun projection(): DoubleArray = ViewerCamera(fov, aspect, near, far).projection()

    /** start above the middle of what is loaded (map centres), a few storeys over its typical ground */
    fun home(mapCentres: List<DoubleArray>): Boolean {
        if (mapCentres.isEmpty()) return false
        val box = Box3(); for (c in mapCentres) box.expandByPoint(c[0], c[1], c[2])
        val ys = mapCentres.map { it[1] }.sorted()
        val c = box.center(); val size = box.size(); val ground = ys[Math.floor(ys.size * 0.3).toInt()]
        position[0] = c[0]; position[1] = ground + 7000; position[2] = c[2] + maxOf(size[0], size[2]) * 0.3
        yaw = 0.0; pitch = -0.35
        return true
    }
    /** behind player 1, looking where they face; `nudge` stops the camera in front of walls (from, want) -> point */
    fun toStart(start: MissionStart, nudge: (DoubleArray, DoubleArray) -> DoubleArray = { _, want -> want }) {
        val x = start.pos[0][0].toDouble(); val y = start.pos[0][1].toDouble(); val z = start.pos[0][2].toDouble(); val a = start.angY[0] * Math.PI / 180
        val head = doubleArrayOf(x, y + 170, z)
        val p = nudge(head, doubleArrayOf(x - StrictMath.sin(a) * 1000, y + 420, z - StrictMath.cos(a) * 1000))
        position[0] = p[0]; position[1] = p[1]; position[2] = p[2]
        yaw = a + Math.PI; pitch = -0.12
    }
    /** right, up, forward in camera space */
    fun move(r: Double, u: Double, f: Double) {
        val cy = StrictMath.cos(yaw); val sy = StrictMath.sin(yaw); val cp = StrictMath.cos(pitch); val sp = StrictMath.sin(pitch)
        val fw = doubleArrayOf(-sy * cp, sp, -cy * cp); val rt = doubleArrayOf(cy, 0.0, -sy)
        for (k in 0..2) position[k] += rt[k] * r
        for (k in 0..2) position[k] += fw[k] * f
        position[1] += u
    }
    /** one finger: look around */
    fun look(dx: Double, dy: Double) { yaw -= dx * 0.004; pitch = maxOf(-1.5, minOf(1.5, pitch - dy * 0.004)) }
    /** two fingers: pinch flies forward / back, the middle slides */
    fun touch2(mx: Double, my: Double, d0: Double, d1: Double) = move(-mx * speed * 0.004, my * speed * 0.004, (d1 - d0) * speed * 0.01)
    /** fly to a point: `dist` away behind and above, looking at it */
    fun lookAt(target: DoubleArray, dist: Double = 1500.0) {
        val off = doubleArrayOf(StrictMath.sin(yaw) * dist, dist * 0.45, StrictMath.cos(yaw) * dist)
        for (k in 0..2) position[k] = target[k] + off[k]
        val f = DoubleArray(3) { target[it] - position[it] }
        yaw = StrictMath.atan2(-f[0], -f[2]); pitch = StrictMath.atan2(f[1], JsMath.hypot(f[0], f[2]))
    }
    fun goTo(pos: DoubleArray, yaw: Double = this.yaw) { position[0] = pos[0]; position[1] = pos[1] + 600; position[2] = pos[2]; this.yaw = yaw; pitch = -0.2 }

    /** a direction's distance check of cull(): Vector3.distanceTo */
    fun distanceTo(c: DoubleArray) = Math.sqrt((position[0] - c[0]) * (position[0] - c[0]) + (position[1] - c[1]) * (position[1] - c[1]) + (position[2] - c[2]) * (position[2] - c[2]))
}

/** cull(): the placements of a near / far pair, and whether a static is drawn */
object MapCull {
    class LodSplit(val near: List<Int>, val far: List<Int>)
    fun lodSplit(cam: MapCamera, centres: List<DoubleArray>, lodDist: Double = 9000.0): LodSplit {
        val near = ArrayList<Int>(); val far = ArrayList<Int>()
        centres.forEachIndexed { i, c -> (if (cam.distanceTo(c) < lodDist) near else far).add(i) }
        return LodSplit(near, far)
    }
    /** kind: map, prop, soldier, sky, marker; hidden = its kind switched off; lodEmpty = no placement left after the split */
    fun visible(cam: MapCamera, kind: String, center: DoubleArray, radius: Double, hidden: Boolean, lodEmpty: Boolean, drawDist: Double): Boolean =
        !hidden && !lodEmpty && (kind == "sky" || kind == "map" || kind == "marker" || cam.distanceTo(center) - radius < drawDist)
}

/** a moving gimmick's frame (animate()): 60 frames a second, looping back to its loop frame */
class GimmickClock(val frames: Long, val loop: Long?) {
    var f = 0.0
    fun advance(dt: Double): Double {
        f += dt * 60
        if (f >= frames) f = if (loop != null && loop < frames && loop != 0xFFFFFFFFL) loop + (f - frames) % maxOf(1L, frames - loop).toDouble() else f % frames
        return f
    }
}

/** setLighting + updateLightDirs: the scene's (scr_*) and the people's (obj_*) light sets, fog, background */
class MapLights {
    // scene uniforms (map, props, sky)
    var keyColor = doubleArrayOf(0.5, 0.49, 0.47); var fillColor = doubleArrayOf(0.12, 0.13, 0.16); var ambOverride = DoubleArray(4)
    var fogColor = DoubleArray(4); var fogRange = doubleArrayOf(0.0, 1.0)
    var keyDir = Three.normalize(-0.45, 0.6, 0.66); var fillDir = Three.normalize(0.7, 0.1, 0.3)
    // the people's
    var oKeyColor = doubleArrayOf(0.5, 0.49, 0.47); var oFillColor = doubleArrayOf(0.12, 0.13, 0.16); var oAmbOverride = DoubleArray(4); var oKeyDir = DoubleArray(3); var oFillDir = DoubleArray(3)
    var background = Three.hexD(0x9db3c6)
    var lighting: MapLighting? = null; private set

    @Suppress("UNCHECKED_CAST")
    private fun v(m: Map<String, Any?>?, k: String): List<Double>? = (m?.get(k) as? List<*>)?.map { (it as Number).toDouble() }
    private fun num(x: Any?) = (x as? Number)?.toDouble() ?: 0.0

    @Suppress("UNCHECKED_CAST")
    fun set(L: MapLighting?) {
        lighting = L
        if (L == null) {
            keyColor = doubleArrayOf(0.5, 0.49, 0.47); fillColor = doubleArrayOf(0.12, 0.13, 0.16); ambOverride = DoubleArray(4)
            oKeyColor = keyColor.copyOf(); oFillColor = fillColor.copyOf(); oAmbOverride = DoubleArray(4); fogColor = DoubleArray(4)
            return
        }
        L.scene?.let { s -> keyColor = v(s, "color")!!.take(3).toDoubleArray(); fillColor = DoubleArray(3); val a = v(s, "ambient")!!; ambOverride = doubleArrayOf(a[0], a[1], a[2], 1.0) }
        L.obj?.let { o ->
            oKeyColor = v(o["key"] as Map<String, Any?>, "color")!!.take(3).toDoubleArray(); oFillColor = v(o["back"] as Map<String, Any?>, "color")!!.take(3).toDoubleArray()
            val a = v(o, "ambient")!!; oAmbOverride = doubleArrayOf(a[0], a[1], a[2], 1.0)
        }
        val fog = L.fog
        if (fog != null) {
            val c = v(fog, "color")!!; fogColor = doubleArrayOf(c[0], c[1], c[2], 1.0); fogRange = doubleArrayOf(num(fog["start"]), num(fog["end"])); background = doubleArrayOf(c[0], c[1], c[2])
        } else fogColor = DoubleArray(4)
    }
    /** world light directions -> view space (the shaders' normals are view space); `view` = the camera's view matrix */
    @Suppress("UNCHECKED_CAST")
    fun updateDirs(view: DoubleArray) {
        val L = lighting
        if (L?.scene != null) { keyDir = Three.transformDirection(v(L.scene, "dir")!!, view); fillDir = doubleArrayOf(0.0, 0.0, 1.0) }
        if (L?.obj != null) { oKeyDir = Three.transformDirection(v(L.obj["key"] as Map<String, Any?>, "dir")!!, view); oFillDir = Three.transformDirection(v(L.obj["back"] as Map<String, Any?>, "dir")!!, view) }
        else { oKeyDir = keyDir.copyOf(); oFillDir = fillDir.copyOf() }
    }
}
