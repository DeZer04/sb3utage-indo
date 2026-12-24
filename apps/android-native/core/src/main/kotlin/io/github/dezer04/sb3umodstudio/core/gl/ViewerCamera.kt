// The character viewer's camera (viewer.js fit() + a three.js PerspectiveCamera and OrbitControls, in plain math):
// column-major 4x4 matrices as DoubleArray(16), the same conventions as Lmt / three.js.
package io.github.dezer04.sb3umodstudio.core.gl

class Box3(var minX: Double = Double.POSITIVE_INFINITY, var minY: Double = Double.POSITIVE_INFINITY, var minZ: Double = Double.POSITIVE_INFINITY,
           var maxX: Double = Double.NEGATIVE_INFINITY, var maxY: Double = Double.NEGATIVE_INFINITY, var maxZ: Double = Double.NEGATIVE_INFINITY) {
    fun isEmpty() = maxX < minX || maxY < minY || maxZ < minZ
    fun expandByPoint(x: Double, y: Double, z: Double) {
        minX = minOf(minX, x); minY = minOf(minY, y); minZ = minOf(minZ, z); maxX = maxOf(maxX, x); maxY = maxOf(maxY, y); maxZ = maxOf(maxZ, z)
    }
    /** setFromBufferAttribute of a position array (xyz floats) */
    fun ofPositions(pos: FloatArray): Box3 { var i = 0; while (i + 2 < pos.size) { expandByPoint(pos[i].toDouble(), pos[i + 1].toDouble(), pos[i + 2].toDouble()); i += 3 }; return this }
    fun union(b: Box3) { minX = minOf(minX, b.minX); minY = minOf(minY, b.minY); minZ = minOf(minZ, b.minZ); maxX = maxOf(maxX, b.maxX); maxY = maxOf(maxY, b.maxY); maxZ = maxOf(maxZ, b.maxZ) }
    fun intersects(b: Box3) = !(b.maxX < minX || b.minX > maxX || b.maxY < minY || b.minY > maxY || b.maxZ < minZ || b.minZ > maxZ)
    fun copy(b: Box3) { minX = b.minX; minY = b.minY; minZ = b.minZ; maxX = b.maxX; maxY = b.maxY; maxZ = b.maxZ }
    fun expandByVector(x: Double, y: Double, z: Double) { minX -= x; minY -= y; minZ -= z; maxX += x; maxY += y; maxZ += z }
    fun center() = doubleArrayOf((minX + maxX) * 0.5, (minY + maxY) * 0.5, (minZ + maxZ) * 0.5)
    fun size() = if (isEmpty()) doubleArrayOf(0.0, 0.0, 0.0) else doubleArrayOf(maxX - minX, maxY - minY, maxZ - minZ)
}

class ViewerCamera(var fov: Double = 30.0, var aspect: Double = 1.0, var near: Double = 1.0, var far: Double = 5000.0) {
    val position = doubleArrayOf(0.0, 110.0, 420.0)
    val target = doubleArrayOf(0.0, 90.0, 0.0)
    var floorVisible = false
    var floorY = 0.0

    /**
     * fit(): frame the meshes (their boxes at the bind pose); with a motion (`world` = posed bone matrices, more than
     * 8 bones), where the posed skeleton is, padded. A character from the front, a rigid prop along its thinnest axis.
     */
    fun fit(boxes: List<Box3>, joints: Int, world: List<DoubleArray>? = null, bones: Int = 0) {
        val box = Box3()
        for (b in boxes) box.union(b)
        if (box.isEmpty()) return
        if (world != null && bones > 8) {
            val posed = Box3(); val size = box.size()
            for (m in world) posed.expandByPoint(m[12], m[13], m[14])
            if (!posed.isEmpty() && !posed.intersects(box)) { box.copy(posed); box.expandByVector(size[0] * 0.25, size[1] * 0.25, size[2] * 0.25) }
            else if (!posed.isEmpty()) box.union(posed)
        }
        val c = box.center(); val s = box.size()
        val r = (maxOf(s[0], s[1], s[2]) * 0.5).let { if (it == 0.0 || it.isNaN()) 10.0 else it }
        val dist = r / StrictMath.sin(fov / 2 * (Math.PI / 180)) * 1.1
        target[0] = c[0]; target[1] = c[1]; target[2] = c[2]
        if (joints >= 4 || s[2] <= s[0] || s[1] >= maxOf(s[0], s[2])) { position[0] = c[0]; position[1] = c[1] + r * 0.15; position[2] = c[2] + dist }
        else { position[0] = c[0] + dist; position[1] = c[1] + r * 0.25; position[2] = c[2] + r * 0.15 }
        near = maxOf(0.1, dist / 100); far = dist * 20
        floorVisible = s[1] > 60
        floorY = box.minY
    }

    /** PerspectiveCamera.updateProjectionMatrix (zoom 1, no view offset) */
    fun projection(): DoubleArray {
        val top = near * Math.tan(Math.PI / 180 * 0.5 * fov); val height = 2 * top; val width = aspect * height; val left = -0.5 * width
        val right = left + width; val bottom = top - height
        val x = 2 * near / (right - left); val y = 2 * near / (top - bottom)
        val a = (right + left) / (right - left); val b = (top + bottom) / (top - bottom)
        val c = -(far + near) / (far - near); val d = -2 * far * near / (far - near)
        return doubleArrayOf(x, 0.0, 0.0, 0.0, 0.0, y, 0.0, 0.0, a, b, c, -1.0, 0.0, 0.0, d, 0.0)
    }

    /** the view matrix: the inverse of the camera looking from position at target, up +Y */
    fun view(): DoubleArray = lookAtView(position, target)

    // ---------------------------------------------------------------------------------------------- orbit controls
    /** rotate around the target (radians: left / up), the polar angle kept inside (0, pi) */
    fun orbit(dTheta: Double, dPhi: Double) {
        val ox = position[0] - target[0]; val oy = position[1] - target[1]; val oz = position[2] - target[2]
        val radius = Math.sqrt(ox * ox + oy * oy + oz * oz)
        if (radius == 0.0) return
        var theta = Math.atan2(ox, oz); var phi = Math.acos((oy / radius).coerceIn(-1.0, 1.0))
        theta -= dTheta; phi = (phi - dPhi).coerceIn(1e-6, Math.PI - 1e-6)
        position[0] = target[0] + radius * Math.sin(phi) * Math.sin(theta)
        position[1] = target[1] + radius * Math.cos(phi)
        position[2] = target[2] + radius * Math.sin(phi) * Math.cos(theta)
    }
    /** move towards the target (scale < 1) or away */
    fun dolly(scale: Double) {
        for (k in 0..2) position[k] = target[k] + (position[k] - target[k]) * scale.coerceIn(0.05, 20.0)
    }
    /** a move on the screen (fractions of the view's height, y down) as a move in the scene at the target's distance */
    fun screenMove(dx: Double, dy: Double): DoubleArray {
        val v = view(); val dist = Math.sqrt((0..2).sumOf { (position[it] - target[it]) * (position[it] - target[it]) })
        val h = 2 * dist * Math.tan(Math.PI / 180 * fov / 2)
        return DoubleArray(3) { k -> (dx * v[k * 4] - dy * v[k * 4 + 1]) * h }
    }
    /** screen-space pan by a fraction of the view height */
    fun pan(dx: Double, dy: Double) {
        val v = view()
        val dist = Math.sqrt((0..2).sumOf { (position[it] - target[it]) * (position[it] - target[it]) })
        val h = 2 * dist * Math.tan(Math.PI / 180 * fov / 2)
        // the camera's right (row 0) and up (row 1) vectors in world space
        for (k in 0..2) { val d = (-dx * v[k * 4] + dy * v[k * 4 + 1]) * h; position[k] += d; target[k] += d }
    }

    companion object {
        fun lookAtView(eye: DoubleArray, at: DoubleArray, up: DoubleArray = doubleArrayOf(0.0, 1.0, 0.0)): DoubleArray {
            var zx = eye[0] - at[0]; var zy = eye[1] - at[1]; var zz = eye[2] - at[2]
            var l = Math.sqrt(zx * zx + zy * zy + zz * zz); if (l == 0.0) { zz = 1.0; l = 1.0 }
            zx /= l; zy /= l; zz /= l
            var xx = up[1] * zz - up[2] * zy; var xy = up[2] * zx - up[0] * zz; var xz = up[0] * zy - up[1] * zx
            l = Math.sqrt(xx * xx + xy * xy + xz * xz)
            if (l == 0.0) { zx += 1e-4; xx = up[1] * zz - up[2] * zy; xy = up[2] * zx - up[0] * zz; xz = up[0] * zy - up[1] * zx; l = Math.sqrt(xx * xx + xy * xy + xz * xz) }
            xx /= l; xy /= l; xz /= l
            val yx = zy * xz - zz * xy; val yy = zz * xx - zx * xz; val yz = zx * xy - zy * xx
            return doubleArrayOf(xx, yx, zx, 0.0, xy, yy, zy, 0.0, xz, yz, zz, 0.0,
                -(xx * eye[0] + xy * eye[1] + xz * eye[2]), -(yx * eye[0] + yy * eye[1] + yz * eye[2]), -(zx * eye[0] + zy * eye[1] + zz * eye[2]), 1.0)
        }
        /** the upper-left 3x3 of a matrix's inverse transpose (normalMatrix), column-major 3x3 */
        fun normalMatrix(mv: DoubleArray): DoubleArray {
            val a = mv[0]; val b = mv[4]; val c = mv[8]; val d = mv[1]; val e = mv[5]; val f = mv[9]; val g = mv[2]; val h = mv[6]; val i = mv[10]
            val A = e * i - f * h; val B = -(d * i - f * g); val C = d * h - e * g
            val det = a * A + b * B + c * C
            val r = if (det == 0.0) 0.0 else 1 / det
            // inverse transpose = cofactor / det (column-major)
            return doubleArrayOf(A * r, B * r, C * r, -(b * i - c * h) * r, (a * i - c * g) * r, -(a * h - b * g) * r, (b * f - c * e) * r, -(a * f - c * d) * r, (a * e - b * d) * r)
        }
    }
}
