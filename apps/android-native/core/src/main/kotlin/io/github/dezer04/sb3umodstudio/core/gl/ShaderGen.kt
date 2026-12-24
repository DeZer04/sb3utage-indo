// The character viewer's shaders and material state (port of viewer.js tevMaterial / simpleMaterial / VERT), kept
// apart from the GL calls so the JVM tests can check them: the fragment text is the studio's own (golden-tested), then
// turned into GLSL ES 3.00 for the phone (validated with glslang). Skinning reads the bone matrices from a texture.
package io.github.dezer04.sb3umodstudio.core.gl

import io.github.dezer04.sb3umodstudio.core.Draw
import io.github.dezer04.sb3umodstudio.core.Gx
import io.github.dezer04.sb3umodstudio.core.Material
import io.github.dezer04.sb3umodstudio.core.TexLayer
import java.math.BigDecimal
import java.math.RoundingMode

/** a material layer with its role by name: _BM colour, _MM mask, _EM sphere map, _AM alpha */
class RoleLayer(val layer: TexLayer, val role: String) {
    val tex get() = layer.tex
    val map get() = layer.map
}

/** GL state of a material, in three.js terms (side 0 front / 1 back / 2 double; factors / equations / depth as three) */
class MaterialState(val side: Int, val transparent: Boolean, val blending: Int, val blendSrc: Int, val blendDst: Int, val blendEquation: Int,
                    val depthTest: Boolean, val depthWrite: Boolean, val depthFunc: Int) {
    /** GLES enums */
    val glBlendSrc get() = FACTOR[blendSrc] ?: GL_ONE
    val glBlendDst get() = FACTOR[blendDst] ?: GL_ZERO
    val glBlendEquation get() = if (blendEquation == 102) GL_FUNC_REVERSE_SUBTRACT else GL_FUNC_ADD
    val glDepthFunc get() = DEPTH[depthFunc] ?: GL_LEQUAL
    /** blending on: custom factors; three's NormalBlending only for transparent materials (src alpha, 1 - src alpha) */
    val blend get() = blending == CUSTOM || transparent

    companion object {
        const val NORMAL = 1; const val CUSTOM = 5
        const val GL_ZERO = 0; const val GL_ONE = 1; const val GL_FUNC_ADD = 0x8006; const val GL_FUNC_REVERSE_SUBTRACT = 0x800B; const val GL_LEQUAL = 0x0203
        val FACTOR = mapOf(200 to 0, 201 to 1, 202 to 0x0300, 203 to 0x0301, 204 to 0x0302, 205 to 0x0303, 206 to 0x0304, 207 to 0x0305, 208 to 0x0306, 209 to 0x0307)
        val DEPTH = mapOf(0 to 0x0200, 1 to 0x0207, 2 to 0x0201, 3 to 0x0203, 4 to 0x0202, 5 to 0x0206, 6 to 0x0204, 7 to 0x0205)
    }
}

/** a draw's material for the GPU: fragment text (studio form), state, render order; simple = the fallback material */
class ViewerMaterial(val tev: Boolean, val fragment: String, val state: MaterialState, val renderOrder: Int, val layers: List<RoleLayer>,
                     val simpleHas: DoubleArray? = null, val simpleHasAlpha: Int = 0, val simpleAlphaCut: Double = 0.5) {
    /** the texture wrap per layer: three's ClampToEdge 1001 / Repeat 1000 / MirroredRepeat 1002 (GX 0 / 1 / 2) */
    fun wrap(v: Int) = WRAP.getOrElse(v) { 1000 }
    companion object { val WRAP = intArrayOf(1001, 1000, 1002) }
}

object ShaderGen {
    fun role(name: String): String = Regex("_([BMEA])M\\d*$", RegexOption.IGNORE_CASE).find(name)?.groupValues?.get(1)?.uppercase()
        ?.let { mapOf("B" to "base", "M" to "mask", "E" to "env", "A" to "alpha")[it] } ?: "base"

    /** JS Number.prototype.toFixed(digits) */
    fun toFixed(v: Double, digits: Int): String {
        if (v.isNaN()) return "NaN"
        if (v < 0) return "-" + toFixed(-v, digits)
        return BigDecimal(v).setScale(digits, RoundingMode.HALF_UP).toPlainString()
    }

    // three.js ShaderMaterial defaults: front side, NormalBlending, depth test / write on, LessEqual
    private fun sideOf(cull: Int) = if (cull == 0) 2 else if (cull == 1) 1 else 0

    /** tevMaterial(): the game's TEV setup as a shader, lit through light channel 0; null when the material has no GX state */
    fun tevMaterial(mat: Material, dr: Draw, layers: List<RoleLayer>): ViewerMaterial? {
        val gx = mat.gx ?: return null
        val used = gx.stages.filter { it.tex != 0 }.map { it.coord }.toHashSet()
        val coords = ArrayList<String>()
        for (i in 0 until 8) {
            if (i !in used) { coords.add("vec2 texcoord$i = vUv;"); continue }
            val src = gx.texgens.getOrNull(i)?.src ?: 5
            val srt = gx.srt.getOrNull(i)?.map { it.toDouble() } ?: listOf(1.0, 1.0, 0.0, 0.0, 0.0)
            val fin = srt.map { if (it.isFinite()) it else 0.0 }
            val ss = fin[0]; val st = fin[1]; val ts = fin[3]; val tt = fin[4]
            fun xf(v: String) = "$v * vec2(${toFixed(if (ss == 0.0) 1.0 else ss, 5)}, ${toFixed(if (st == 0.0) 1.0 else st, 5)}) + vec2(${toFixed(ts, 5)}, ${toFixed(tt, 5)})"
            coords.add(when (src) {
                1, 3, 4 -> "vec2 texcoord$i = vec2(n.x * 0.5 + 0.5, 0.5 - n.y * 0.5);"
                6 -> "vec2 texcoord$i = ${xf("vUvB")};"
                0 -> "vec2 texcoord$i = ${xf("vPos.xy * 0.01")};"
                else -> "vec2 texcoord$i = ${xf("vUv")};"
            })
        }
        val ch = gx.chans[0]
        fun col(c: DoubleArray) = "vec4(" + c.joinToString(", ") { toFixed(it, 5) } + ")"
        val cc = ch.ctrlC; val ca = ch.ctrlA
        val frag = """
uniform sampler2D tMap0; uniform sampler2D tMap1; uniform sampler2D tMap2; uniform sampler2D tMap3;
uniform sampler2D tMap4; uniform sampler2D tMap5; uniform sampler2D tMap6; uniform sampler2D tMap7;
uniform vec3 keyDir; uniform vec3 keyColor; uniform vec3 fillDir; uniform vec3 fillColor;
uniform float highlight; uniform int debugMode;
uniform vec4 ambOverride; uniform vec4 fogColor; uniform vec2 fogRange;
varying vec2 vUv; varying vec2 vUvB; varying vec3 vPos; varying vec3 vNormal; varying vec4 vColor; varying vec3 vView;
void main() {
  vec3 n = normalize(vNormal);
  if (!gl_FrontFacing) n = -n;
  ${coords.joinToString("\n  ")}
  // light channel 0: material and ambient colour from the register or the vertex, lit when enabled
  vec4 matC = ${col(ch.mat)}, ambC = ${col(ch.amb)};
  ${if (cc and 1 != 0L) "matC.rgb = vColor.rgb;" else ""} ${if (ca and 1 != 0L) "matC.a = vColor.a;" else ""}
  ${if (cc and 64 != 0L) "ambC.rgb = vColor.rgb;" else ""} ${if (ca and 64 != 0L) "ambC.a = vColor.a;" else ""}
  if (ambOverride.w > 0.5) ambC.rgb = ambOverride.rgb;
  vec3 diff = keyColor * max(dot(n, keyDir), 0.0) + fillColor * max(dot(n, fillDir), 0.0);
  float spec = pow(max(dot(n, normalize(keyDir + normalize(vView))), 0.0), 12.0) * 0.35;
  vec4 ras0 = vec4(${if (cc and 2 != 0L) "clamp(ambC.rgb + diff, 0.0, 1.0) * matC.rgb" else "matC.rgb"}, ${if (ca and 2 != 0L) "clamp(ambC.a + spec, 0.0, 1.0) * matC.a" else "matC.a"});
  if (debugMode == 1) ras0 = vec4(ambC.rgb * matC.rgb, 0.0);
  vec4 ras1 = vec4(0.0);
  ${Gx.tevFragment(gx)}
  vec3 c = tevOut.rgb;
  if (debugMode == 2) c = texture2D(tMap0, texcoord0).rgb;
  if (debugMode == 3) c = n * 0.5 + 0.5;
  if (fogColor.a > 0.0) c = mix(c, fogColor.rgb, clamp((length(vView) - fogRange.x) / max(1.0, fogRange.y - fogRange.x), 0.0, 1.0) * fogColor.a);
  c = mix(c, vec3(1.0, 0.85, 0.2), highlight * 0.45);
  gl_FragColor = vec4(c, tevOut.a);
}"""
        val b = gx.blend; val z = gx.zmode
        val F = intArrayOf(200, 201, 208, 209, 204, 205, 206, 207); val DF = intArrayOf(200, 201, 202, 203, 204, 205, 206, 207)
        val custom = b.enable != 0
        val state = MaterialState(sideOf(mat.cull), custom, if (custom) MaterialState.CUSTOM else MaterialState.NORMAL,
            if (custom) F[b.src] else 204, if (custom) DF[b.dst] else 205, if (custom && b.sub != 0) 102 else 100,
            if (z.set) z.enable != 0 else true, if (z.set) z.update != 0 else true,
            if (z.set) intArrayOf(0, 2, 4, 3, 6, 7, 5, 1)[z.func] else 3)
        return ViewerMaterial(true, frag, state, (if (dr.xlu || state.transparent) 1000 else 0) + dr.prio, layers)
    }

    const val SIMPLE_FRAG = """
uniform sampler2D tBase;
uniform sampler2D tMask;
uniform sampler2D tEnv;
uniform sampler2D tAlpha;
uniform float hasAlpha;
uniform vec4 has;          // base, mask, env, chrome strength
uniform vec3 keyDir;
uniform vec3 keyColor;
uniform vec3 fillDir;
uniform vec3 fillColor;
uniform vec3 ambient;
uniform vec3 rimColor;
uniform float alphaCut;
uniform float highlight;
uniform vec4 fogColor; uniform vec2 fogRange;
varying vec2 vUv;
varying vec3 vNormal;
varying vec4 vColor;
varying vec3 vView;
void main() {
  vec3 n = normalize(vNormal);
  if (!gl_FrontFacing) n = -n;
  vec4 base = has.x > 0.5 ? texture2D(tBase, vUv) : vec4(0.75, 0.75, 0.75, 1.0);
  if (hasAlpha > 0.5) base.a = texture2D(tAlpha, vUv).r;
  if (base.a < alphaCut) discard;
  vec3 light = ambient + keyColor * max(dot(n, keyDir), 0.0) + fillColor * max(dot(n, fillDir), 0.0);
  vec2 s = n.xy * 0.5 + 0.5;
  vec3 env = has.z > 0.5 ? texture2D(tEnv, vec2(s.x, 1.0 - s.y)).rgb : vec3(0.0);
  vec3 mask = has.y > 0.5 ? texture2D(tMask, vUv).rgb : base.rgb;
  vec3 c = base.rgb * vColor.rgb * light + mask * env * has.w * (0.15 + 0.35 * light);
  float rim = pow(1.0 - clamp(dot(n, normalize(vView)), 0.0, 1.0), 3.0);
  c += rimColor * rim;
  if (fogColor.a > 0.0) c = mix(c, fogColor.rgb, clamp((length(vView) - fogRange.x) / max(1.0, fogRange.y - fogRange.x), 0.0, 1.0) * fogColor.a);
  c = mix(c, vec3(1.0, 0.85, 0.2), highlight * 0.45);
  gl_FragColor = vec4(c, has.x > 0.5 || hasAlpha > 0.5 ? base.a : 1.0);
}"""

    /**
     * simpleMaterial(): the fallback (colour x light + mask x sphere map); `available(name)` = the texture was found.
     * The texture of each role is base / mask / env / alpha (a mask alone becomes the base).
     */
    fun simpleMaterial(mat: Material, dr: Draw, layers: List<RoleLayer>, available: (String) -> Boolean): ViewerMaterial {
        fun pick(r: String) = layers.firstOrNull { it.role == r }
        var base = pick("base"); var mask = pick("mask")
        val env = pick("env"); val alpha = pick("alpha")
        if (base == null && mask != null) { base = mask; mask = null }
        fun has(L: RoleLayer?) = L != null && available(L.tex)
        val transparent = mat.xlu || dr.xlu
        val state = MaterialState(sideOf(mat.cull), transparent, MaterialState.NORMAL, 204, 205, 100, true, true, 3)
        return ViewerMaterial(false, SIMPLE_FRAG, state, (if (dr.xlu || transparent) 1000 else 0) + dr.prio, layers,
            doubleArrayOf(if (has(base)) 1.0 else 0.0, if (has(mask)) 1.0 else 0.0, if (has(env)) 1.0 else 0.0, if (mask != null) 1.0 else 0.55),
            if (has(alpha)) 1 else 0, if (mat.xlu || dr.xlu) 0.25 else 0.5)
    }

    /** buildMeshes()'s material choice for a draw */
    fun materialFor(mat: Material, dr: Draw, available: (String) -> Boolean): ViewerMaterial {
        val layers = mat.layers.map { RoleLayer(it, role(it.tex)) }
        return tevMaterial(mat, dr, layers) ?: simpleMaterial(mat, dr, layers, available)
    }

    // -------------------------------------------------------------------------------------------- GLSL ES 3.00
    /** the studio's fragment text (WebGL 1 style, three.js prefix) as a complete GLSL ES 3.00 fragment shader */
    fun esFragment(studioFrag: String): String =
        "#version 300 es\nprecision highp float;\nprecision highp int;\nout highp vec4 fragColor;\n" +
            studioFrag.replace(Regex("\\bvarying\\b"), "in").replace(Regex("\\btexture2D\\("), "texture(").replace(Regex("\\bgl_FragColor\\b"), "fragColor")

    /**
     * The vertex shader (VERT of viewer.js with three.js's skinning chunks): four bone matrices from `boneTexture`
     * (RGBA32F, 4 texels a bone, row 0), skinned position and normal, optional instancing (a placed prop).
     */
    fun esVertex(instanced: Boolean, skinned: Boolean = true): String = buildString {
        append("#version 300 es\nprecision highp float;\nprecision highp int;\n")
        if (instanced) append("#define USE_INSTANCING\n")
        if (skinned) append("#define USE_SKINNING\n")
        append(
            """
in vec3 position; in vec3 normal; in vec2 uv; in vec2 uvB; in vec4 color4;
#ifdef USE_SKINNING
in vec4 skinIndex; in vec4 skinWeight;
uniform highp sampler2D boneTexture;
mat4 getBoneMatrix(const in float i) {
  int j = 4 * int(i + 0.5);
  return mat4(texelFetch(boneTexture, ivec2(j, 0), 0), texelFetch(boneTexture, ivec2(j + 1, 0), 0),
              texelFetch(boneTexture, ivec2(j + 2, 0), 0), texelFetch(boneTexture, ivec2(j + 3, 0), 0));
}
#endif
#ifdef USE_INSTANCING
in mat4 instanceMatrix;
#endif
uniform mat4 modelViewMatrix; uniform mat4 projectionMatrix; uniform mat3 normalMatrix;
out vec2 vUv; out vec2 vUvB; out vec3 vPos; out vec3 vNormal; out vec4 vColor; out vec3 vView;
void main() {
  vec3 objectNormal = normal;
  vec3 transformed = position;
#ifdef USE_SKINNING
  mat4 bx = getBoneMatrix(skinIndex.x), by = getBoneMatrix(skinIndex.y), bz = getBoneMatrix(skinIndex.z), bw = getBoneMatrix(skinIndex.w);
  mat4 skinMatrix = skinWeight.x * bx + skinWeight.y * by + skinWeight.z * bz + skinWeight.w * bw;
  objectNormal = (skinMatrix * vec4(objectNormal, 0.0)).xyz;
  vec4 p = vec4(transformed, 1.0);
  transformed = (bx * p * skinWeight.x + by * p * skinWeight.y + bz * p * skinWeight.z + bw * p * skinWeight.w).xyz;
#endif
#ifdef USE_INSTANCING
  transformed = (instanceMatrix * vec4(transformed, 1.0)).xyz;
  objectNormal = mat3(instanceMatrix) * objectNormal;
#endif
  vec4 mv = modelViewMatrix * vec4(transformed, 1.0);
  vNormal = normalize(normalMatrix * objectNormal);
  vUv = uv;
  vUvB = uvB;
  vPos = position;
  vColor = color4;
  vView = -mv.xyz;
  gl_Position = projectionMatrix * mv;
}
""")
    }

    /** a solid colour for helpers (floor disc, bone lines): position only */
    const val ES_SOLID_VERT = "#version 300 es\nprecision highp float;\nin vec3 position;\nuniform mat4 mvp;\nvoid main() { gl_Position = mvp * vec4(position, 1.0); }\n"
    /** the same with a placement per instance (the officers' capsules, the start cones) */
    const val ES_SOLID_INST_VERT = "#version 300 es\nprecision highp float;\nin vec3 position;\nin mat4 instanceMatrix;\nuniform mat4 mvp;\nvoid main() { gl_Position = mvp * instanceMatrix * vec4(position, 1.0); }\n"
    /** an import before it is added (viewer: MeshBasicMaterial of model3d.js): its picture, or the bronze #b08d57, unlit */
    const val ES_PREVIEW_FRAG = "#version 300 es\nprecision highp float;\nin vec2 vUv;\nuniform sampler2D tBase;\nuniform float hasTex;\nuniform float alphaCut;\nout vec4 fragColor;\n" +
        "void main() {\n  vec4 c = hasTex > 0.5 ? texture(tBase, vUv) : vec4(0.690, 0.553, 0.341, 1.0);\n  if (c.a < alphaCut) discard;\n  fragColor = vec4(c.rgb, 1.0);\n}\n"
    const val ES_SOLID_FRAG = "#version 300 es\nprecision highp float;\nuniform vec4 color;\nout vec4 fragColor;\nvoid main() { fragColor = color; }\n"
}
