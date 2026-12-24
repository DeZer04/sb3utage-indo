// MT Framework XFS ("\0SFX", Wii big-endian, version 8): a class schema and one object tree (port of xfs.js).
//   0x00 "\0SFX", u16 version, u16 flags, u32 class count, u32 definition size (data at 0x10 + it)
//   0x10 u32[class count] class offsets (from 0x10); a class: u32 DTI hash, u16 property count << 1, u16 0, then per
//        property 0x38 bytes: u32 name offset (from 0x10), u8 type, u8 attributes, u16 value size << 1, 48 bytes
//   data: an object = u16 (0x8000 | class index), u16 object id, u32 size (from this field on), then every property
//        of its class in order as u32 count + count values. A name can repeat in a class: its values collect in an array.
package io.github.dezer04.sb3umodstudio.core

class XfsProp(val name: String, val type: Int, val attr: Int, val size: Int)
class XfsClass(val hash: Long, val props: List<XfsProp>)
class XfsSchema(val version: Int, val classes: List<XfsClass>, val dataAt: Int)

/** a resource value (type 0x80): type name + path */
class XfsResource(val type: String, val path: String) : JsonValue { override fun toJson() = jo("type" to type, "path" to path) }

/** an object: `$class` hash, `$id`, properties in schema order (a value, a list for arrays, an [XfsMulti] for repeats) */
class XfsObject(val cls: Long, val id: Int) : JsonValue {
    val props = LinkedHashMap<String, Any?>()
    operator fun get(name: String): Any? = props[name]
    override fun toJson(): Any? {
        val m = LinkedHashMap<String, Any?>()
        m["\$class"] = cls; m["\$id"] = id
        for ((k, v) in props) m[k] = Xfs.jsonValue(v)
        return m
    }
}
/** the values of a property name that repeats in its class (mGenerate x12) */
class XfsMulti : ArrayList<Any?>()

class XfsResult(val root: XfsObject?, val schema: XfsSchema, val warnings: List<String>)

object Xfs {
    val TYPES = mapOf(1 to "class", 2 to "classref", 3 to "bool", 4 to "u8", 5 to "u16", 6 to "u32", 7 to "u64", 8 to "s8", 9 to "s16", 10 to "s32",
        11 to "s64", 12 to "f32", 13 to "f64", 14 to "string", 15 to "color", 16 to "point", 17 to "size", 18 to "rect", 19 to "matrix", 20 to "vector3",
        21 to "vector4", 22 to "quaternion", 32 to "cstring", 34 to "float2", 35 to "float3", 36 to "float4", 45 to "sphere", 47 to "aabb", 54 to "range",
        55 to "rangef", 64 to "vector2")
    private val FLOATS = setOf(16, 17, 18, 19, 20, 21, 22, 34, 35, 36, 45, 47, 55, 64)
    const val TYPE = 0x006f4d08

    fun isXfs(d: ByteArray) = d.size > 16 && d[0].toInt() == 0 && d[1].toInt() == 0x53 && d[2].toInt() == 0x46 && d[3].toInt() == 0x58

    fun schema(d: ByteArray): XfsSchema {
        if (!isXfs(d)) throw IllegalArgumentException("not an XFS")
        val n = d.s32(8)
        if (Guard.strict && 0x10 + 4L * n > d.size) throw Outside(0x10 + 4L * n, 1, d.size.toLong())
        val classes = (0 until n).map { i ->
            val c = 0x10 + d.s32(0x10 + 4 * i); val cnt = d.be16(c + 4) shr 1
            XfsClass(d.be32(c), (0 until cnt).map { k ->
                val p = c + 8 + 0x38 * k
                XfsProp(d.cstr(0x10 + d.s32(p)), d.u8(p + 4), d.u8(p + 5), d.be16(p + 6) shr 1)
            })
        }
        return XfsSchema(d.be16(4), classes, 0x10 + d.s32(12))
    }

    private fun value(d: ByteArray, p: Int, type: Int, size: Int): Pair<Any?, Int> = when (type) {
        3, 4 -> d.u8(p) to 1
        8 -> d.s8(p) to 1
        5 -> d.be16(p) to 2
        9 -> d.s16(p) to 2
        6 -> d.be32(p) to 4
        10 -> d.s32(p) to 4
        12 -> d.f32(p) to 4
        14, 32 -> { var e = p; while (e < d.size && d[e].toInt() != 0) e++; d.cstr(p) to (e - p + 1) }
        15 -> listOf(d.u8(p), d.u8(p + 1), d.u8(p + 2), d.u8(p + 3)) to 4
        0x80 -> {
            if (d[p].toInt() == 0) null to 1
            else {
                var e = p + 1
                while (e < d.size && d[e].toInt() != 0) e++
                var e2 = e + 1
                while (e2 < d.size && d[e2].toInt() != 0) e2++
                if (Guard.strict && e2 >= d.size) throw Outside(d.size.toLong(), 1, d.size.toLong())
                val t = d.cstr(p + 1); val path = if (e + 1 < d.size) d.cstr(e + 1) else ""
                (if (t == "null") null else XfsResource(t, path)) to (e2 + 1 - p)
            }
        }
        else -> if (type in FLOATS && size % 4 == 0) List(size / 4) { d.f32(p + 4 * it) } to size
        else if (Guard.strict && p + size > d.size) throw Outside(p.toLong(), size.toLong(), d.size.toLong())
        else d.copyOfRange(p, minOf(d.size, p + size)) to size
    }

    /** the object tree; strict: throw when an object's size does not match its fields */
    fun parse(d: ByteArray, strict: Boolean = true): XfsResult {
        val sch = schema(d); val cls = sch.classes; val warnings = ArrayList<String>()
        var steps = 0L; val most = 2L * d.size + 2_000_000                // values without bytes of their own never end the data
        fun obj(p: Int): Pair<XfsObject?, Int> {
            val head = d.be16(p)
            if (head and 0x8000 == 0) return null to 4
            val c = cls.getOrNull(head and 0x7FFF) ?: throw IllegalArgumentException("XFS: class ${head and 0x7FFF} tidak ada")
            val size = d.s32(p + 4); val start = p + 8
            val o = XfsObject(c.hash, d.be16(p + 2))
            var q = start
            for (pr in c.props) {
                val n = d.be32(q); q += 4
                if (n > 1_000_000) throw IllegalArgumentException("XFS: ${pr.name}: $n nilai")
                val vals = ArrayList<Any?>()
                for (k in 0 until n.toInt()) {
                    if (Guard.strict && ++steps > most) throw Stuck()
                    if (pr.type == 1 || pr.type == 2) { val (v, len) = obj(q); vals.add(v); q += len }
                    else { val (v, len) = value(d, q, pr.type, pr.size); vals.add(v); q += len }
                }
                val v: Any? = if (n == 1L && pr.attr and 0x20 == 0) vals[0] else vals
                if (o.props.containsKey(pr.name)) {
                    val old = o.props[pr.name]
                    val multi = if (old is XfsMulti) old else XfsMulti().also { it.add(old); o.props[pr.name] = it }
                    multi.add(v)
                } else o.props[pr.name] = v
            }
            if (q != p + 4 + size) {
                val m = "XFS: objek kelas ${java.lang.Long.toHexString(c.hash)} ${q - p - 4} byte, tabel $size"
                if (strict) throw IllegalArgumentException(m)
                warnings.add(m)
            }
            return o to (4 + size)
        }
        val (root) = obj(sch.dataAt)
        return XfsResult(root, sch, warnings)
    }

    /** every object of the tree (depth first) */
    fun objects(o: Any?): List<XfsObject> {
        val out = ArrayList<XfsObject>()
        lateinit var walk: (Any?) -> Unit
        fun visit(v: Any?) {
            if (v is List<*>) { for (e in v) if (e is XfsObject || e is List<*>) walk(e) }
            else if (v is XfsObject) walk(v)
        }
        walk = { x ->
            if (x is XfsObject) { out.add(x); for (v in x.props.values) visit(v) }
            else if (x is List<*>) for (v in x) visit(v)
        }
        walk(o)
        return out
    }

    /** JSON form of a value (bytes as "bytes:<hex>", what the golden script writes) */
    fun jsonValue(v: Any?): Any? = when (v) {
        is ByteArray -> "bytes:" + hex(v)
        is List<*> -> v.map { jsonValue(it) }
        else -> v
    }
}
